package com.example.passportphoto

import android.media.ExifInterface
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

// Guidance only: reads the live frames, never changes the photo.
// `crop` is the visible frame (the shared viewport) in upright image coordinates; any shape.
// The detected face box is ~80% of the full head (chin to top of hair), so the allowed face-box height follows the
// size's head range; for 2 × 2 in that's 40–55% of the height, centred ~48% down.
fun judge(faces: List<Face>, crop: android.graphics.Rect, spec: PhotoSpec): Pair<Boolean, String> {
    if (faces.isEmpty()) return false to "Looking for your face…"
    if (faces.size > 1) return false to "Only one person in the photo"
    val f = faces[0]; val bb = f.boundingBox
    val nh = bb.height() / crop.height().toFloat()
    val nx = (bb.centerX() - crop.left) / crop.width().toFloat()
    val ny = (bb.centerY() - crop.top) / crop.height().toFloat()
    val minH = spec.headMin * 0.8f; val maxH = spec.headMax * 0.8f
    val targetY = spec.chin - 0.46f * (minH + maxH) / 2f
    return when {
        nh < minH -> false to "Move closer"
        nh > maxH -> false to "Move back"
        abs(nx - 0.5f) > 0.08f || abs(ny - targetY) > 0.08f -> false to "Center your face in the oval"
        abs(f.headEulerAngleZ) > 7 || abs(f.headEulerAngleY) > 10 || abs(f.headEulerAngleX) > 10 ->
            false to "Hold your head straight"
        // Only framing is checked live; eyes, expression and lighting are checked on the photo in Review.
        else -> true to "Looks good. Hold still and tap the round button"
    }
}

// Rotate a rect given in sensor-buffer coordinates (bufW × bufH) into the upright image, rotated by `rot` degrees.
fun uprightRect(r: android.graphics.Rect, bufW: Int, bufH: Int, rot: Int): android.graphics.Rect = when (rot) {
    90 -> android.graphics.Rect(bufH - r.bottom, r.left, bufH - r.top, r.right)
    180 -> android.graphics.Rect(bufW - r.right, bufH - r.bottom, bufW - r.left, bufH - r.top)
    270 -> android.graphics.Rect(r.top, bufW - r.right, r.bottom, bufW - r.left)
    else -> android.graphics.Rect(r)
}

/** Make sure the JPEG's rotation tag matches what CameraX reports; only rewrites the file if it doesn't. */
private fun setRotation(file: File, degrees: Int) {
    val want = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
    val exif = ExifInterface(file.path)
    val has = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    if (has == want || (has == ExifInterface.ORIENTATION_UNDEFINED && want == ExifInterface.ORIENTATION_NORMAL)) return
    exif.setAttribute(ExifInterface.TAG_ORIENTATION, want.toString())
    exif.saveAttributes()
}

@Composable
fun CameraScreen(onPhoto: (Uri) -> Unit, onClose: () -> Unit, onTips: () -> Unit, spec: PhotoSpec = US_PASSPORT) {
    val ctx = LocalContext.current
    val owner = ctx as ComponentActivity
    // Back camera first: passport offices recommend having someone else take the photo.
    var front by remember { mutableStateOf(false) }
    var tip by remember { mutableStateOf("Looking for your face…") }
    var good by remember { mutableStateOf(false) }
    // Spoken hints, for people who can't read the screen (e.g. glasses off for the photo). Remembered between launches.
    val prefs = remember { ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var voice by remember { mutableStateOf(prefs.getBoolean("voice", false)) }
    val speaker = rememberSpeaker()
    // Auto-capture: once the pose has been good for a moment, count down 3-2-1 and take the photo. Remembered.
    var auto by remember { mutableStateOf(prefs.getBoolean("auto", true)) }
    var count by remember { mutableStateOf<Int?>(null) }      // countdown number on screen, or null
    var shooting by remember { mutableStateOf(false) }
    // Face detection flickers frame to frame; only treat the pose as lost after it's been bad for 0.6 s.
    var steady by remember { mutableStateOf(false) }
    LaunchedEffect(good) { if (good) steady = true else { delay(600); steady = false } }

    var lastSpoken by remember { mutableStateOf("") }
    var lastSpokenAt by remember { mutableStateOf(0L) }
    LaunchedEffect(tip, voice, steady, auto) {
        // During an auto countdown the countdown does the talking.
        if (!voice || (auto && steady)) { if (!voice) speaker.stop(); return@LaunchedEffect }
        delay(700)                       // let quick back-and-forth changes settle before speaking
        val text = tip.removeSuffix("…")
        // Skip a hint that flickered away and straight back: it was just said.
        if (text == lastSpoken && System.currentTimeMillis() - lastSpokenAt < 4000) delay(4000)
        // Say it, repeat once after 8 s and once after 15 s if it still applies, then stay quiet until it changes.
        for (pause in listOf(8000L, 15000L, -1L)) {
            speaker.say(text); lastSpoken = text; lastSpokenAt = System.currentTimeMillis()
            if (pause < 0) break
            delay(pause)
        }
    }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val scope = rememberCoroutineScope()
    val exec = remember { Executors.newSingleThreadExecutor() }
    val detector = remember {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .build()
        )
    }
    val view = remember {
        PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE   // TextureView: the default SurfaceView can't be flipped
        }
    }

    fun shoot() {
        if (shooting) return
        shooting = true
        val file = File(File(ctx.cacheDir, "images").apply { mkdirs() }, "shot.jpg")
        fun failed() {
            shooting = false
            Toast.makeText(ctx, "Couldn’t take the photo. Try again.", Toast.LENGTH_LONG).show()
        }
        // Taken in memory, because saving straight to a file crops it to the preview. The whole photo is kept so Adjust has
        // spare room above and below the head.
        capture.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rot = image.imageInfo.rotationDegrees
                val bytes = image.use { val buf = it.planes[0].buffer; buf.rewind(); ByteArray(buf.remaining()).also(buf::get) }
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        try { file.writeBytes(bytes); setRotation(file, rot); true } catch (e: java.io.IOException) { false }
                    }
                    if (ok) onPhoto(Uri.fromFile(file)) else failed()
                }
            }
            override fun onError(e: ImageCaptureException) = failed()
        })
    }
    LaunchedEffect(steady, auto) {
        count = null
        if (!auto || !steady || shooting) return@LaunchedEffect
        // About 2.7 s from a good pose to the photo: a short hold, "Hold still", then a quick 3-2-1.
        delay(400)                                   // pose must hold briefly before the countdown starts
        if (voice) speaker.say("Hold still")
        delay(600)
        for (i in 3 downTo 1) { count = i; if (voice) speaker.say("$i"); delay(560) }
        count = null
        shoot()
    }
    BackHandler { onClose() }
    DisposableEffect(Unit) { onDispose { detector.close(); exec.shutdown() } }

    DisposableEffect(front) {
        val future = ProcessCameraProvider.getInstance(ctx)
        val main = ContextCompat.getMainExecutor(ctx)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(exec) { proxy ->
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                val rot = proxy.imageInfo.rotationDegrees
                // The viewport crop arrives in sensor-buffer coordinates; face boxes are in upright coordinates.
                val crop = uprightRect(proxy.cropRect, proxy.width, proxy.height, rot)
                detector.process(InputImage.fromMediaImage(media, rot))
                    .addOnSuccessListener { faces -> judge(faces, crop, spec).let { good = it.first; tip = it.second } }
                    .addOnCompleteListener { proxy.close() }
            }
            // One viewport in the photo's shape for preview and analysis, so the face is judged on exactly what's visible in the
            // frame. The photo itself is kept whole (see shoot); Adjust then frames the head automatically.
            val viewPort = ViewPort.Builder(android.util.Rational((spec.widthMm * 10).toInt(), (spec.heightMm * 10).toInt()), view.display?.rotation ?: android.view.Surface.ROTATION_0)
                .setScaleType(ViewPort.FILL_CENTER).build()
            val group = UseCaseGroup.Builder().setViewPort(viewPort)
                .addUseCase(preview).addUseCase(capture).addUseCase(analysis).build()
            provider.unbindAll()
            provider.bindToLifecycle(owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, group)
        }, main)
        onDispose { future.addListener({ future.get().unbindAll() }, main) }
    }

    // The camera screen is always dark, so the status bar icons must be light while it's open.
    DisposableEffect(Unit) {
        val bars = WindowCompat.getInsetsController(owner.window, owner.window.decorView)
        val status = bars.isAppearanceLightStatusBars; val nav = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false; bars.isAppearanceLightNavigationBars = false
        onDispose { bars.isAppearanceLightStatusBars = status; bars.isAppearanceLightNavigationBars = nav }
    }

    MaterialTheme(colorScheme = DarkColors) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClose) { Icon(Icons.Filled.Close, "Close camera") }
                    Spacer(Modifier.weight(1f))
                    IconButton({ voice = !voice; prefs.edit().putBoolean("voice", voice).apply(); if (!voice) speaker.say("Voice guidance off") }) {
                        Icon(
                            painterResource(if (voice) R.drawable.ic_volume_on else R.drawable.ic_volume_off),
                            if (voice) "Voice guidance on. Tap to turn off." else "Voice guidance off. Tap to turn on.",
                            tint = if (voice) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onTips) { Icon(Icons.Outlined.Info, "Photo tips") }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().aspectRatio(spec.aspect).clipToBounds()) {
                        // PreviewView mirrors the front camera. Flip it back so the preview matches the saved photo.
                        AndroidView({ view }, Modifier.fillMaxSize(), update = { it.scaleX = if (front) -1f else 1f })
                        Canvas(Modifier.fillMaxSize()) { drawFramingGuide(spec, good) }
                        count?.let { n ->
                            Text(
                                "$n", Modifier.align(Alignment.Center), color = Color.White,
                                style = MaterialTheme.typography.displayLarge.copy(
                                    fontSize = 120.sp, shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 16f)
                                ),
                            )
                        }
                        // Live hint, over the shoulders so it never covers the face.
                        Text(
                            when { count != null -> "Hold still…"; auto && steady -> "Looks good. Hold still…"; else -> tip },
                            Modifier.align(Alignment.BottomCenter).padding(12.dp)
                                .background(if (good) Color(0xE61F6B40) else Color(0xCC111A23), CircleShape)
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                            color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        FilterChip(
                            selected = auto,
                            onClick = { auto = !auto; prefs.edit().putBoolean("auto", auto).apply() },
                            label = { Text(if (auto) "Auto on" else "Auto off") },
                            modifier = Modifier.semantics {
                                contentDescription = if (auto) "Auto capture on. Tap to turn off." else "Auto capture off. Tap to turn on."
                            },
                        )
                    }
                    // Shutter: a white disc inside a ring.
                    Box(
                        Modifier.size(80.dp).alpha(if (shooting) 0.4f else 1f).border(4.dp, Color.White, CircleShape).padding(9.dp)
                            .clip(CircleShape).background(Color.White)
                            .clickable(enabled = !shooting, role = Role.Button) { shoot() }
                            .semantics { contentDescription = "Take photo" },
                    )
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        FilledTonalIconButton({ front = !front }, Modifier.size(52.dp)) {
                            Icon(painterResource(R.drawable.ic_flip_camera), if (front) "Switch to back camera" else "Switch to front camera")
                        }
                    }
                }
            }
        }
    }
}
