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
fun judge(faces: List<Face>, w: Int, h: Int, spec: PhotoSpec): Pair<Boolean, String> {
    if (faces.isEmpty()) return false to "Looking for your face…"
    if (faces.size > 1) return false to "Only one person in the photo"
    val f = faces[0]; val sq = min(w, h).toFloat(); val bb = f.boundingBox
    val nh = bb.height() / sq
    val nx = (bb.centerX() - (w - sq) / 2) / sq
    val ny = (bb.centerY() - (h - sq) / 2) / sq
    return when {
        nh < 0.40f -> false to "Move closer"
        nh > 0.55f -> false to "Move back"
        abs(nx - 0.5f) > 0.08f || abs(ny - 0.48f) > 0.08f -> false to "Center your face in the oval"
        abs(f.headEulerAngleZ) > 7 || abs(f.headEulerAngleY) > 10 || abs(f.headEulerAngleX) > 10 ->
            false to "Look straight at the camera, head level"
        (f.leftEyeOpenProbability ?: 1f) < 0.5f || (f.rightEyeOpenProbability ?: 1f) < 0.5f -> false to "Open both eyes"
        !spec.smileAllowed && (f.smilingProbability ?: 0f) > 0.5f -> false to "Neutral expression, no smile"
        else -> true to "Looks good. Hold still and tap Capture"
    }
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
    LaunchedEffect(tip, voice) {
        if (!voice) { speaker.stop(); return@LaunchedEffect }
        delay(700)                       // let quick back-and-forth changes settle before speaking
        while (true) { speaker.say(tip.removeSuffix("…")); delay(5000) }
    }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val exec = remember { Executors.newSingleThreadExecutor() }
    val detector = remember {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL).build()
        )
    }
    val view = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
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
                val w = if (rot % 180 == 0) proxy.width else proxy.height
                val h = if (rot % 180 == 0) proxy.height else proxy.width
                detector.process(InputImage.fromMediaImage(media, rot))
                    .addOnSuccessListener { faces -> judge(faces, w, h, spec).let { good = it.first; tip = it.second } }
                    .addOnCompleteListener { proxy.close() }
            }
            provider.unbindAll()
            provider.bindToLifecycle(
                owner, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA,
                preview, capture, analysis
            )
        }, main)
        onDispose { future.addListener({ future.get().unbindAll() }, main) }
    }

    Column(Modifier.safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Position your face", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            FilterChip(
                selected = voice,
                onClick = { voice = !voice; prefs.edit().putBoolean("voice", voice).apply(); if (!voice) speaker.say("Voice guidance off") },
                label = { Text(if (voice) "Voice on" else "Voice off") },
                modifier = Modifier.semantics { contentDescription = if (voice) "Voice guidance on. Tap to turn off." else "Voice guidance off. Tap to turn on." },
            )
            TextButton(onClick = onTips) { Text("Tips") }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(1f).border(2.dp, MaterialTheme.colorScheme.primary).clipToBounds()) {
            AndroidView({ view }, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) { drawFramingGuide(spec, good) }
        }
        Text(tip, style = MaterialTheme.typography.titleMedium, color = if (good) Color(0xFF2E9E5B) else MaterialTheme.colorScheme.onSurface)
        Text("Best taken by someone else, a few steps back, against a plain white wall. Fit the head in the oval.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val file = File(File(ctx.cacheDir, "images").apply { mkdirs() }, "shot.jpg")
                capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(ctx),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(r: ImageCapture.OutputFileResults) = onPhoto(Uri.fromFile(file))
                        override fun onError(e: ImageCaptureException) {
                            Toast.makeText(ctx, "Couldn’t take the photo. Try again.", Toast.LENGTH_LONG).show()
                        }
                    })
            }) { Text("Capture") }
            OutlinedButton(onClick = { front = !front }) { Text("Flip camera") }
            OutlinedButton(onClick = onClose) { Text("Cancel") }
        }
    }
}
