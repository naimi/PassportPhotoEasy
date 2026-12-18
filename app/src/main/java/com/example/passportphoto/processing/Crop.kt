package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Offset
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

// Framing and cropping. Pixels are only modified by the optional white background and light correction.

// Keep the photo covering the whole frame (fw × fh on screen) while it's dragged. `s` = screen px per photo px.
fun clampOff(o: Offset, s: Float, b: Bitmap, fw: Float, fh: Float) = Offset(
    o.x.coerceIn(fw - b.width * s, 0f), o.y.coerceIn(fh - b.height * s, 0f)
)

// Smallest scale at which the photo still covers the whole frame.
fun coverScale(b: Bitmap, fw: Float, fh: Float) = max(fw / b.width, fh / b.height)

// The part of the photo visible in the frame, at the photo's own resolution.
fun cropFrame(b: Bitmap, off: Offset, s: Float, fw: Float, fh: Float): Bitmap {
    val cw = (fw / s).roundToInt().coerceIn(1, b.width)
    val ch = (fh / s).roundToInt().coerceIn(1, b.height)
    val x = (-off.x / s).roundToInt().coerceIn(0, b.width - cw)
    val y = (-off.y / s).roundToInt().coerceIn(0, b.height - ch)
    return Bitmap.createBitmap(b, x, y, cw, ch)
}

// Cap the long side at 1200 px, keeping the shape.
fun capSize(c: Bitmap, maxSide: Int = 1200): Bitmap {
    val long = max(c.width, c.height)
    if (long <= maxSide) return c
    val k = maxSide.toFloat() / long
    return Bitmap.createScaledBitmap(c, (c.width * k).roundToInt(), (c.height * k).roundToInt(), true)
}

// Final output: the framed crop, long side capped at 1200 px, optionally with light corrected and on white.
// Also returns why the white background wasn't applied (null if it was, or wasn't asked for), and whether the light
// correction lightened shadows on the face.
/** `turned`: degrees the photo was turned to level the eyes, 0 if it wasn't. */
class FinalCrop(val bitmap: Bitmap, val segMsg: String?, val shadowsLifted: Boolean, val turned: Float = 0f)

suspend fun finalCrop(
    b: Bitmap, off: Offset, s: Float, fw: Float, fh: Float, whiten: Boolean, enhance: EnhanceLevel? = null, straighten: Boolean = false,
): FinalCrop {
    var crop = capSize(cropFrame(b, off, s, fw, fh))
    var turned = 0f
    if (straighten) eyeLine(largestFace(crop, details = true))?.let { (roll, pivot) ->
        // Level small tilts only: a bigger one usually comes with a turned head, which turning the photo can't fix.
        if (abs(roll) in STRAIGHTEN_MIN..STRAIGHTEN_MAX) {
            crop = cropFrameTurned(b, off, s, fw, fh, crop.width, crop.height, -roll, pivot); turned = roll
        }
    }
    val e = enhance?.let { enhancePhoto(crop, it) }
    val c = e?.bitmap ?: crop
    val lifted = e?.shadowsLifted == true
    if (!whiten) return FinalCrop(c, null, lifted, turned)
    return try { FinalCrop(placeOnWhite(c, SegEngine.SUBJECT, refine = false), null, lifted, turned) }
    catch (ex: NoFaceException) { FinalCrop(c, "No face found, so the background wasn’t replaced.", lifted, turned) }
    catch (ex: Exception) { FinalCrop(c, "Couldn’t replace the background, so the original is kept.", lifted, turned) }
}

const val STRAIGHTEN_MIN = 0.8f   // degrees; less isn't visible
const val STRAIGHTEN_MAX = 15f

/**
 * How far the eyes are from level, in degrees (positive: the eye on the right of the image is lower), and the point
 * between them. Null without both eye landmarks.
 */
fun eyeLine(f: Face?): Pair<Float, android.graphics.PointF>? {
    f ?: return null
    val l = f.getLandmark(FaceLandmark.LEFT_EYE)?.position; val r = f.getLandmark(FaceLandmark.RIGHT_EYE)?.position
    if (l != null && r != null) return eyeAngle(l.x, l.y, r.x, r.y) to android.graphics.PointF((l.x + r.x) / 2f, (l.y + r.y) / 2f)
    // No eye points: use the face's own roll angle (positive there is counter-clockwise, the opposite of ours),
    // turning around where the eyes usually are in the face box.
    val bb = f.boundingBox
    return -f.headEulerAngleZ to android.graphics.PointF(bb.exactCenterX(), bb.top + bb.height() * 0.4f)
}

fun eyeAngle(ax: Float, ay: Float, bx: Float, by: Float): Float {
    val (x0, y0, x1, y1) = if (ax <= bx) floatArrayOf(ax, ay, bx, by) else floatArrayOf(bx, by, ax, ay)
    return Math.toDegrees(kotlin.math.atan2((y1 - y0).toDouble(), (x1 - x0).toDouble())).toFloat()
}

/**
 * The same part of the photo as cropFrame, at `outW` × `outH`, turned `deg` clockwise around `pivot` (in output
 * pixels). Taken from the whole photo, so the corners show what was really there; past the photo's edge, its edge
 * pixels are stretched.
 */
fun cropFrameTurned(b: Bitmap, off: Offset, s: Float, fw: Float, fh: Float, outW: Int, outH: Int, deg: Float, pivot: android.graphics.PointF): Bitmap {
    val cw = (fw / s).roundToInt().coerceIn(1, b.width)
    val x = (-off.x / s).roundToInt().coerceIn(0, b.width - cw)
    val ch = (fh / s).roundToInt().coerceIn(1, b.height)
    val y = (-off.y / s).roundToInt().coerceIn(0, b.height - ch)
    val k = outW.toFloat() / cw
    val m = android.graphics.Matrix().apply { postTranslate(-x.toFloat(), -y.toFloat()); postScale(k, k); postRotate(deg, pivot.x, pivot.y) }
    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
    }
    android.graphics.Canvas(out).drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), paint)
    return out
}
