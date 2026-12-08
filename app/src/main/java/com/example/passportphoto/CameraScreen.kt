package com.example.passportphoto

import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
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
import kotlinx.coroutines.delay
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
        else -> true to "Looks good. Hold still and tap Capture"
    }
}

// Rotate a rect given in sensor-buffer coordinates (bufW × bufH) into the upright image, rotated by `rot` degrees.
fun uprightRect(r: android.graphics.Rect, bufW: Int, bufH: Int, rot: Int): android.graphics.Rect = when (rot) {
    90 -> android.graphics.Rect(bufH - r.bottom, r.left, bufH - r.top, r.right)
    180 -> android.graphics.Rect(bufW - r.right, bufH - r.bottom, bufW - r.left, bufH - r.top)
    270 -> android.graphics.Rect(r.top, bufW - r.right, r.bottom, bufW - r.left)
    else -> android.graphics.Rect(r)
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
    val exec = remember { Executors.newSingleThreadExecutor() }
    val detector = remember {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .build()
        )
    }
    val view = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }

    fun shoot() {
        if (shooting) return
        shooting = true
        val file = File(File(ctx.cacheDir, "images").apply { mkdirs() }, "shot.jpg")
        capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) = onPhoto(Uri.fromFile(file))
                override fun onError(e: ImageCaptureException) {
                    shooting = false
                    Toast.makeText(ctx, "Couldn’t take the photo. Try again.", Toast.LENGTH_LONG).show()
                }
            })
    }
    LaunchedEffect(steady, auto) {
        count = null
        if (!auto || !steady || shooting) return@LaunchedEffect
        delay(800)                                   // pose must hold briefly before the countdown starts
        if (voice) speaker.say("Hold still")
        delay(700)
        for (i in 3 downTo 1) { count = i; if (voice) speaker.say("$i"); delay(1000) }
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
            // One viewport in the photo's shape for preview, photo and analysis, so the saved photo is cropped to exactly what was
            // visible in the frame. Without it, the preview (often a 16:9 stream) shows a tighter area than the 4:3 photo.
            val viewPort = ViewPort.Builder(android.util.Rational((spec.widthMm * 10).toInt(), (spec.heightMm * 10).toInt()), view.display?.rotation ?: android.view.Surface.ROTATION_0)
                .setScaleType(ViewPort.FILL_CENTER).build()
            val group = UseCaseGroup.Builder().setViewPort(viewPort)
                .addUseCase(preview).addUseCase(capture).addUseCase(analysis).build()
            provider.unbindAll()
            provider.bindToLifecycle(owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, group)
        }, main)
        onDispose { future.addListener({ future.get().unbindAll() }, main) }
    }

    Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Take photo", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            FilterChip(
                selected = voice,
                onClick = { voice = !voice; prefs.edit().putBoolean("voice", voice).apply(); if (!voice) speaker.say("Voice guidance off") },
                label = { Text(if (voice) "Voice on" else "Voice off") },
                modifier = Modifier.semantics { contentDescription = if (voice) "Voice guidance on. Tap to turn off." else "Voice guidance off. Tap to turn on." },
            )
            FilterChip(
                selected = auto,
                onClick = { auto = !auto; prefs.edit().putBoolean("auto", auto).apply() },
                label = { Text("Auto") },
                modifier = Modifier.padding(start = 6.dp).semantics {
                    contentDescription = if (auto) "Auto capture on. Tap to turn off." else "Auto capture off. Tap to turn on."
                },
            )
            TextButton(onClick = onTips) { Text("Tips") }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(spec.aspect).border(2.dp, MaterialTheme.colorScheme.primary).clipToBounds()) {
            AndroidView({ view }, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) { drawFramingGuide(spec, good) }
            count?.let { n ->
                Text(
                    "$n", Modifier.align(Alignment.Center), color = Color.White,
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = 120.sp, shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 16f)
                    ),
                )
            }
        }
        Text(
            when { count != null -> "Hold still…"; auto && steady -> "Looks good. Hold still…"; else -> tip },
            style = MaterialTheme.typography.titleMedium, color = if (good) Color(0xFF2E9E5B) else MaterialTheme.colorScheme.onSurface)
        Text("Fit your head in the oval.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { shoot() }, enabled = !shooting) { Text("Capture") }
            OutlinedButton(onClick = { front = !front }) { Text("Flip camera") }
            OutlinedButton(onClick = onClose) { Text("Cancel") }
        }
    }
}
