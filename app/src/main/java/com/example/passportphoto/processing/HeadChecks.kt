package com.example.passportphoto.processing

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.Sections
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.max
import kotlin.math.roundToInt

// Top of hair comes from the person cutout; chin and eyes from face detection. Runs on a ≤ 512 px copy for speed.
suspend fun measureHead(c: Bitmap): HeadMeasure? {
    val img = if (max(c.width, c.height) > 512) {
        val k = 512f / max(c.width, c.height)
        Bitmap.createScaledBitmap(c, (c.width * k).roundToInt(), (c.height * k).roundToInt(), true)
    } else c
    val face = largestFace(img, details = true) ?: return null
    val h = img.height.toFloat()

    val chin = face.getContour(FaceContour.FACE)?.points?.maxOfOrNull { it.y } ?: return null
    val le = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
    val re = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
    val eyes = if (le != null && re != null) (le.y + re.y) / 2f else return null

    val (mask, mw, mh) = try { personMask(img) } catch (e: Exception) { return null }
    // Look for the top of the hair only above the face, in a band about twice the face's width.
    val bb = face.boundingBox
    val sx = mw / img.width.toFloat()
    val x0 = ((bb.centerX() - bb.width()) * sx).roundToInt().coerceIn(0, mw - 1)
    val x1 = ((bb.centerX() + bb.width()) * sx).roundToInt().coerceIn(x0, mw - 1)
    val need = max(2, mw / 100)
    var top = -1
    for (y in 0 until mh) {
        var cnt = 0
        for (x in x0..x1) if (mask[y * mw + x] > 0.5f) cnt++
        if (cnt >= need) { top = y; break }
    }
    if (top < 0) return null
    val maskTop = top / mh.toFloat()
    val eyesOpen = listOfNotNull(face.leftEyeOpenProbability, face.rightEyeOpenProbability).minOrNull()
    return HeadMeasure(
        refineHairTop(img, maskTop, bb), chin / h, eyes / h, cheekDiff(img, face),
        eyesOpen, face.smilingProbability, face.headEulerAngleZ, face.headEulerAngleY, face.headEulerAngleX,
        bb.exactCenterX() / img.width,
    )
}

// Side lighting: compare the brightness of a small skin patch on each cheek (from face landmarks), so hair or
// background beside the face can't skew it. Returns |left - right| / average, or null if the cheeks weren't found.
fun cheekDiff(img: Bitmap, face: com.google.mlkit.vision.face.Face): Float? {
    val lc = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position ?: return null
    val rc = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position ?: return null
    val rad = max(2, (face.boundingBox.width() * 0.07f).roundToInt())
    fun patch(cx: Float, cy: Float): Float {
        var sum = 0f; var cnt = 0
        for (y in (cy - rad).roundToInt()..(cy + rad).roundToInt()) for (x in (cx - rad).roundToInt()..(cx + rad).roundToInt()) {
            if (x !in 0 until img.width || y !in 0 until img.height) continue
            val p = img.getPixel(x, y)
            sum += 0.2126f * android.graphics.Color.red(p) + 0.7152f * android.graphics.Color.green(p) + 0.0722f * android.graphics.Color.blue(p)
            cnt++
        }
        return if (cnt > 0) sum / cnt else 0f
    }
    val l = patch(lc.x, lc.y); val r = patch(rc.x, rc.y)
    return kotlin.math.abs(l - r) / max(1f, (l + r) / 2f)
}

// The coarse cutout often spills onto the wall above the head. Sample the wall colour around the cutout's
// top edge, then scan down to the first rows where a solid share of pixels clearly differ from it: real hair.
// Only ever moves the line down, never past the top of the face box. Skipped if the wall there is busy.
fun refineHairTop(img: Bitmap, maskTop: Float, bb: android.graphics.Rect): Float {
    val w = img.width; val h = img.height
    val x0 = (bb.centerX() - bb.width() / 2).coerceIn(0, w - 1)
    val x1 = (bb.centerX() + bb.width() / 2).coerceIn(x0, w - 1)
    val bw = x1 - x0 + 1
    val start = ((maskTop - 0.03f) * h).roundToInt().coerceAtLeast(0)
    val sampleEnd = ((maskTop + 0.01f) * h).roundToInt().coerceAtMost(h - 1)
    val end = bb.top.coerceIn(0, h - 1)
    if (sampleEnd - start < 3 || end <= start) return maskTop
    val px = IntArray(w * (end - start + 1))
    img.getPixels(px, 0, w, 0, start, w, end - start + 1)
    fun at(x: Int, y: Int) = px[(y - start) * w + x]

    var n = 0f; var sr = 0f; var sg = 0f; var sb = 0f; var sq = 0f
    for (y in start..sampleEnd) for (x in x0..x1) {
        val p = at(x, y); val r = android.graphics.Color.red(p).toFloat()
        val g = android.graphics.Color.green(p).toFloat(); val b = android.graphics.Color.blue(p).toFloat()
        n++; sr += r; sg += g; sb += b; sq += r * r + g * g + b * b
    }
    sr /= n; sg /= n; sb /= n
    val std = kotlin.math.sqrt(max(0f, sq / n - (sr * sr + sg * sg + sb * sb)))
    if (std > 25f) return maskTop  // busy wall: colour can't separate hair reliably

    // Cutout reaches the top edge: either it spilled onto the wall, or the head really is cut off and the sample above is
    // hair, not wall. The top corners show the wall, so if the sample matches neither corner, it's hair: keep the top as is.
    if (maskTop < 0.03f) {
        val cw = max(2, (w * 0.06f).roundToInt()).coerceAtMost(w)
        fun matchesWall(from: Int): Boolean {
            var k = 0; var r = 0f; var g = 0f; var b = 0f
            for (y in start..sampleEnd) for (x in from until from + cw) {
                val p = at(x, y); k++
                r += android.graphics.Color.red(p); g += android.graphics.Color.green(p); b += android.graphics.Color.blue(p)
            }
            val dr = r / k - sr; val dg = g / k - sg; val db = b / k - sb
            return dr * dr + dg * dg + db * db <= 45f * 45f
        }
        if (!matchesWall(0) && !matchesWall(w - cw)) return maskTop
    }

    val need = max(3, (bw * 0.08f).roundToInt())
    fun hairRow(y: Int): Boolean {
        var c = 0
        for (x in x0..x1) {
            val p = at(x, y)
            val dr = android.graphics.Color.red(p) - sr; val dg = android.graphics.Color.green(p) - sg; val db = android.graphics.Color.blue(p) - sb
            if (dr * dr + dg * dg + db * db > 45f * 45f) c++
        }
        return c >= need
    }
    // Need three hair rows in a row, so a single strand or noise doesn't count.
    for (y in start..end - 2) if (hairRow(y) && hairRow(y + 1) && hairRow(y + 2)) return max(maskTop, y / h.toFloat())
    return maskTop
}

/**
 * Head size and eye height. `zoomedOut`: the photo can't be zoomed out further without leaving blank edges; `atTop`: its top
 * edge is already in view, so it can't be dragged down. Then the only fix for a head that's too big is another photo.
 */
fun headChecks(m: HeadMeasure?, spec: PhotoSpec, zoomedOut: Boolean = false, atTop: Boolean = false): List<Check> {
    val farther = "Your head is too close to fit. Retake from a step farther away."
    val shrink = if (zoomedOut) farther else "Pinch to zoom out."
    val size = Sections.SIZE
    if (m == null) return listOf(
        Check(Status.CHECK, "No face found. Retake the photo.", "Face the camera, then fit your head in the oval.", size)
    )
    val out = mutableListOf<Check>()
    val pct = (m.head * 100).roundToInt()
    val lo = (spec.headMin * 100).roundToInt(); val hi = (spec.headMax * 100).roundToInt()
    // "Close to the limit" is normally the last 2% inside it. A range as narrow as India's 80–85% has no room for that, and
    // the measurement can be a little off, so there it's the first 2% outside.
    val slack = if (spec.headStrict && hi - lo < 10) 2 else 0
    val close = if (slack > 0) pct < lo || pct > hi else pct <= lo + 2 || pct >= hi - 2
    out += when {
        // Dragging down to show the hair only helps if the eyes can drop a little and still be high enough.
        m.top <= 0.005f -> Check(Status.FIX, "Top of head is cut off",
            if (!zoomedOut) "Pinch to zoom out or drag the photo down."
            else if (!atTop && (!spec.eyeCheck || m.eyesFromBottom > spec.eyeMin + 0.03f)) "Drag the photo down." else farther, size)
        pct < lo && !spec.headStrict -> Check(Status.CHECK, "Head may be too small ($pct%)", "Typically ${spec.headLabel}; check your form. Pinch to zoom in.", size)
        pct > hi && !spec.headStrict -> Check(Status.CHECK, "Head may be too large ($pct%)", "Typically ${spec.headLabel}; check your form. $shrink", size)
        pct < lo - slack -> Check(Status.FIX, "Head too small ($pct%)", "Needs ${spec.headLabel}. Pinch to zoom in.", size)
        pct > hi + slack -> Check(Status.FIX, "Head too large ($pct%)", "Needs ${spec.headLabel}. $shrink", size)
        close -> Check(Status.CHECK, "Head size $pct%: close to the limit", "Needs ${spec.headLabel}. Aim for the middle of the oval.", size)
        else -> Check(Status.PASS, "Head size $pct%", "Needs ${spec.headLabel}, chin to top of hair.", size)
    }
    if (!spec.eyeCheck) return out
    val eye = (m.eyesFromBottom * 100).roundToInt()
    out += when {
        // Raising the eyes by dragging up needs that much space above the hair; otherwise the head has to get smaller.
        m.eyesFromBottom < spec.eyeMin -> Check(Status.FIX, "Eyes too low ($eye% from bottom)",
            "Needs ${spec.eyeLabel}. " + when {
                spec.eyeMin - m.eyesFromBottom <= m.top -> "Drag the photo up."
                zoomedOut -> farther
                else -> "Pinch to zoom out, then drag the photo up."
            }, size)
        m.eyesFromBottom > spec.eyeMax -> Check(Status.FIX, "Eyes too high ($eye% from bottom)", "Needs ${spec.eyeLabel}. Drag the photo down.", size)
        else -> Check(Status.PASS, "Eye height $eye% from bottom", "Needs ${spec.eyeLabel}.", size)
    }
    return out
}

/** Eyes, expression and head angle, judged on the taken photo (the camera only checks framing). */
fun poseChecks(m: HeadMeasure?, spec: PhotoSpec): List<Check> {
    if (m == null) return emptyList()   // headChecks already reports that no face was measured
    val pose = Sections.POSE
    val out = mutableListOf<Check>()
    m.eyesOpen?.let { e ->
        out += when {
            e < 0.3f -> Check(Status.FIX, "Eyes may be closed", "Retake with both eyes open.", pose)
            e < 0.6f -> Check(Status.CHECK, "Eyes may be half closed", "Make sure both eyes are fully open.", pose)
            else -> Check(Status.PASS, "Eyes open", section = pose)
        }
    }
    m.smiling?.let { sm ->
        out += when {
            !spec.smileAllowed && sm > 0.7f -> Check(Status.FIX, "Smiling", "A neutral expression is required. Retake without smiling.", pose)
            !spec.smileAllowed && sm > 0.45f -> Check(Status.CHECK, "May be smiling", "A neutral expression is required.", pose)
            spec.smileAllowed && sm > 0.9f -> Check(Status.CHECK, "Big smile", "A natural smile is fine, but keep your mouth closed.", pose)
            else -> Check(Status.PASS, if (spec.smileAllowed) "Expression looks fine" else "Neutral expression", section = pose)
        }
    }
    // Thresholds from 12 test selfies: roll ≤ 1.4°, yaw ≤ 5.4°, pitch 2–9° (phone held a little below eye level).
    val tilt = kotlin.math.abs(m.roll); val turn = kotlin.math.abs(m.yaw); val updown = kotlin.math.abs(m.pitch)
    out += when {
        tilt > 7f -> Check(Status.FIX, "Head is tilted", "Keep your head level and retake.", pose)
        turn > 12f -> Check(Status.FIX, "Not facing the camera", "Look straight at the camera and retake.", pose)
        updown > 14f -> Check(Status.FIX, "Camera isn’t at eye level", "Hold the camera level with your eyes and retake.", pose)
        tilt > 4f || turn > 8f -> Check(Status.CHECK, "Head slightly turned or tilted", "Face the camera straight on, head level.", pose)
        updown > 8f -> Check(Status.CHECK, "Camera a little below or above eye level", "For best results, hold the camera level with your eyes.", pose)
        else -> Check(Status.PASS, "Facing the camera, head straight", section = pose)
    }
    return out
}
