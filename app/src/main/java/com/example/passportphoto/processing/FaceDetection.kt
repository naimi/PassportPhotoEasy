package com.example.passportphoto.processing

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

// Largest face in the bitmap, or null if none was found (or detection failed).
// With details = true it also returns landmarks (eyes) and contours (face outline, for the chin).
suspend fun largestFace(src: Bitmap, details: Boolean = false): Face? {
    val opts = FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
    if (details) opts.setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL).setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
    val det = FaceDetection.getClient(opts.build())
    return try {
        val faces = suspendCancellableCoroutine { cont ->
            det.process(InputImage.fromBitmap(src, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
    } catch (e: Exception) { null } finally { det.close() }
}

suspend fun detectFace(src: Bitmap): android.graphics.Rect? = largestFace(src)?.boundingBox
