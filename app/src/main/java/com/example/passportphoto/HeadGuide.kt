package com.example.passportphoto

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.max
import kotlin.math.roundToInt

object Guide {
    val headColor = Color(0xFFFFC53D)
}

/** Measured positions as fractions of the photo height from the top. */
data class HeadMeasure(
    val top: Float, val chin: Float, val eyes: Float,
    val cheekDiff: Float? = null,   // brightness difference between the cheeks, relative to their average (0 = even)
    val eyesOpen: Float? = null,    // lower of the two eye-open probabilities (0–1)
    val smiling: Float? = null,     // smiling probability (0–1)
    val roll: Float = 0f, val yaw: Float = 0f, val pitch: Float = 0f,   // head angles in degrees
    val centerX: Float = 0.5f,      // face centre, as a fraction of the width
) {
    val head get() = chin - top
    val eyesFromBottom get() = 1f - eyes
}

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

fun headChecks(m: HeadMeasure?, spec: PhotoSpec): List<Check> {
    val size = Sections.SIZE
    if (m == null) return listOf(
        Check(Status.CHECK, "Couldn’t measure head size", "No face found. Face the camera, then fit your head in the oval.", size)
    )
    val out = mutableListOf<Check>()
    val pct = (m.head * 100).roundToInt()
    val lo = (spec.headMin * 100).roundToInt(); val hi = (spec.headMax * 100).roundToInt()
    out += when {
        m.top <= 0.005f -> Check(Status.FIX, "Top of head is cut off", "Pinch to zoom out or drag the photo down.", size)
        pct < lo && !spec.headStrict -> Check(Status.CHECK, "Head may be too small ($pct%)", "Typically ${spec.headLabel}; check your form. Pinch to zoom in.", size)
        pct > hi && !spec.headStrict -> Check(Status.CHECK, "Head may be too large ($pct%)", "Typically ${spec.headLabel}; check your form. Pinch to zoom out.", size)
        pct < lo -> Check(Status.FIX, "Head too small ($pct%)", "Needs ${spec.headLabel}. Pinch to zoom in.", size)
        pct > hi -> Check(Status.FIX, "Head too large ($pct%)", "Needs ${spec.headLabel}. Pinch to zoom out.", size)
        pct <= lo + 2 || pct >= hi - 2 -> Check(Status.CHECK, "Head size $pct%: close to the limit", "Needs ${spec.headLabel}. Aim for the middle of the oval.", size)
        else -> Check(Status.PASS, "Head size $pct%", "Needs ${spec.headLabel}, chin to top of hair.", size)
    }
    if (!spec.eyeCheck) return out
    val eye = (m.eyesFromBottom * 100).roundToInt()
    out += when {
        m.eyesFromBottom < spec.eyeMin -> Check(Status.FIX, "Eyes too low ($eye% from bottom)", "Needs ${spec.eyeLabel}. Drag the photo up.", size)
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

/**
 * Draw `block` in the 2 × 2 in reference layout (US passport geometry, in an h × h square) and fit it to `spec`:
 * centred horizontally, scaled so the head is the right size, and moved so the chin lands on spec.chin.
 * Lets one drawing serve every photo size. For the US passport itself this is the identity.
 */
inline fun DrawScope.inPersonLayout(spec: PhotoSpec, crossinline block: DrawScope.() -> Unit) {
    val w = size.width; val h = size.height; val ref = US_PASSPORT
    val k = (spec.chin - spec.ovalTop) / (ref.chin - ref.ovalTop)
    val dx = (w - h) / 2f
    withTransform({
        translate(0f, (spec.chin - ref.chin) * h)
        scale(k, k, Offset(dx + 0.5f * h, ref.chin * h))
        translate(dx, 0f)
    }) { block() }
}

/** Framing guide: one oval for the head. Hair top at its top edge and chin at its bottom gives a mid-range head
 *  with the eyes in range. Turns green once the measured photo passes. */
fun DrawScope.drawFramingGuide(spec: PhotoSpec, ok: Boolean = false) = inPersonLayout(spec) {
    val h = size.height; val w = h          // drawn in the 2 × 2 in reference layout (see inPersonLayout)
    val ref = US_PASSPORT
    val top = h * ref.ovalTop
    val color = if (ok) Status.PASS.color else Guide.headColor
    val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round, pathEffect = if (ok) null else PathEffect.dashPathEffect(floatArrayOf(24f, 16f)))
    drawOval(color, Offset(w * 0.29f, top), Size(w * 0.42f, h * ref.chin - top), style = stroke)
    // Neck and shoulders below the oval, so the head stays straight and the shoulders are in the photo.
    val chin = ref.chin
    // Neck about 22% of the frame wide (roughly half the face width). The neck lines start where the oval is that
    // wide, so they join the oval instead of hanging off its narrow bottom tip.
    val neck = 0.11f; val rx = 0.21f
    val cy = (ref.ovalTop + chin) / 2f; val ry = (chin - ref.ovalTop) / 2f
    val neckTop = cy + ry * kotlin.math.sqrt(1f - (neck / rx) * (neck / rx))
    val shoulders = Path().apply {
        for (side in listOf(-1f, 1f)) {
            fun x(f: Float) = w * (0.5f + side * f)
            moveTo(x(neck), h * neckTop)
            cubicTo(x(neck), h * (chin + 0.04f), x(neck + 0.005f), h * (chin + 0.08f), x(0.17f), h * (chin + 0.10f))
            cubicTo(x(0.30f), h * (chin + 0.115f), x(0.43f), h * (chin + 0.15f), x(0.49f), h * (chin + 0.24f))   // shoulder, out to the side
        }
    }
    drawPath(shoulders, color, style = stroke)
}

/** The drawn example person, placed the way a passing photo should be. `look` switches on one mistake at a time
 *  for the guideline cards. Coordinates are fractions of the photo: x of the width, y of the height. */
fun DrawScope.drawExamplePerson(spec: PhotoSpec, look: Look = Look()) {
    // The person is drawn in the 2 × 2 in reference layout (an h × h square) and fitted to `spec` by inPersonLayout.
    val fullW = size.width; val h = size.height; val w = h
    fun o(x: Float, y: Float) = Offset(w * x, h * y)
    fun Path.m(x: Float, y: Float) = moveTo(w * x, h * y)
    fun Path.l(x: Float, y: Float) = lineTo(w * x, h * y)
    fun Path.q(x1: Float, y1: Float, x: Float, y: Float) = quadraticBezierTo(w * x1, h * y1, w * x, h * y)
    fun Path.c(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = cubicTo(w * x1, h * y1, w * x2, h * y2, w * x, h * y)

    // Palette.
    val skinLight = Color(0xFFF0CBA8); val skin = Color(0xFFE2B48C); val skinShade = Color(0xFFC99671)
    val hairDark = Color(0xFF2E211A); val hairLight = Color(0xFF5A4232)
    val shirtLight = if (look.whiteShirt) Color(0xFFFAFAFA) else Color(0xFF6A82A3)
    val shirtDark = if (look.whiteShirt) Color(0xFFEDEDED) else Color(0xFF4C6283)
    val ink = Color(0xFF2B211C); val lip = Color(0xFFB5685E); val lipDark = Color(0xFF8E4A42)

    val ref = US_PASSPORT
    val hairTop = ref.ovalTop                               // top of the hair = top of the oval
    val chin = ref.chin                                     // bottom of the chin = bottom of the oval
    val eyeY = 1f - (ref.eyeMin + ref.eyeMax) / 2f          // middle of the allowed eye range
    val faceTop = hairTop + 0.065f

    // Face outline: rounded forehead, cheeks, tapering jaw, soft chin.
    val face = Path().apply {
        m(0.5f, faceTop)
        c(0.60f, faceTop, 0.668f, 0.24f, 0.668f, 0.36f)
        c(0.668f, 0.48f, 0.65f, 0.56f, 0.60f, 0.63f)
        c(0.565f, chin - 0.02f, 0.535f, chin, 0.5f, chin)
        c(0.465f, chin, 0.435f, chin - 0.02f, 0.40f, 0.63f)
        c(0.35f, 0.56f, 0.332f, 0.48f, 0.332f, 0.36f)
        c(0.332f, 0.24f, 0.40f, faceTop, 0.5f, faceTop)
        close()
    }

    // Everything stays inside the photo square.
    clipRect {
    drawRect(Color.White)
    if (look.busyBackground) {
        drawRect(Color(0xFFD9D4CC))
        var y = 0f
        while (y < h) { drawRect(Color(0xFFB9B1A5), Offset(0f, y), Size(fullW, h * 0.025f)); y += h * 0.07f }
        drawRect(Color(0xFF8A7F70), Offset(fullW * 0.06f, 0f), Size(fullW * 0.03f, h))
    }

    inPersonLayout(spec) {
    withTransform({ if (look.closeUp) scale(1.45f, 1.45f, o(0.5f, 0.42f)) }) {
        if (look.shadow) drawOval(Color.Black.copy(alpha = 0.16f), o(0.40f, hairTop + 0.03f), Size(w * 0.44f, h * 0.64f))

        // Shoulders with a crew-neck collar.
        val shirt = Path().apply {
            m(0.06f, 1.02f); l(0.06f, 0.93f)
            c(0.09f, 0.84f, 0.24f, 0.80f, 0.40f, 0.785f)
            l(0.60f, 0.785f)
            c(0.76f, 0.80f, 0.91f, 0.84f, 0.94f, 0.93f)
            l(0.94f, 1.02f); close()
        }
        drawPath(shirt, Brush.verticalGradient(listOf(shirtLight, shirtDark), h * 0.78f, h))
        if (look.whiteShirt) drawPath(shirt, Color(0xFFCFCFCF), style = Stroke(w * 0.006f))
        // Neck, with a shadow under the jaw.
        val neck = Path().apply {
            m(0.44f, 0.60f); l(0.56f, 0.60f)
            c(0.56f, 0.70f, 0.575f, 0.77f, 0.59f, 0.80f)
            q(0.5f, 0.84f, 0.41f, 0.80f)
            c(0.425f, 0.77f, 0.44f, 0.70f, 0.44f, 0.60f); close()
        }
        drawPath(neck, skinShade)
        drawPath(neck, Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.22f), Color.Transparent), h * (chin - 0.01f), h * (chin + 0.07f)))
        // Collar band.
        drawPath(Path().apply { m(0.405f, 0.795f); q(0.5f, 0.85f, 0.595f, 0.795f) }, shirtDark, style = Stroke(w * 0.014f, cap = StrokeCap.Round))

        rotate(look.tilt, o(0.5f, chin)) {
            // Hair behind the head.
            val back = Path().apply {
                m(0.338f, 0.40f)
                c(0.30f, 0.36f, 0.29f, 0.26f, 0.32f, 0.20f)
                c(0.35f, 0.14f, 0.42f, hairTop, 0.5f, hairTop)
                c(0.58f, hairTop, 0.65f, 0.14f, 0.68f, 0.20f)
                c(0.71f, 0.26f, 0.70f, 0.36f, 0.662f, 0.40f)
                l(0.5f, 0.40f); close()
            }
            drawPath(back, Brush.verticalGradient(listOf(hairLight, hairDark), h * hairTop, h * 0.40f))

            // Ears.
            for ((x, dir) in listOf(0.334f to -1f, 0.666f to 1f)) {
                drawOval(skinShade, o(x - 0.026f, 0.355f), Size(w * 0.052f, h * 0.105f))
                drawArc(skin.copy(alpha = 0.8f), if (dir < 0) 100f else -80f, 160f, false,
                    o(x - 0.014f, 0.375f), Size(w * 0.028f, h * 0.06f), style = Stroke(w * 0.006f, cap = StrokeCap.Round))
            }

            // Face with soft shading, then cheeks.
            drawPath(face, Brush.radialGradient(listOf(skinLight, skin, skinShade), o(0.47f, 0.37f), w * 0.26f))
            if (look.shadow) clipPath(face) { drawRect(Color.Black.copy(alpha = 0.26f), o(0.5f, 0f), Size(w * 0.5f, h)) }

            // Hair over the forehead, parted on one side, with a few highlight strands.
            val fringe = Path().apply {
                m(0.332f, 0.34f)
                c(0.325f, 0.18f, 0.42f, hairTop + 0.015f, 0.52f, hairTop + 0.015f)
                c(0.63f, hairTop + 0.015f, 0.678f, 0.19f, 0.668f, 0.34f)
                c(0.65f, 0.25f, 0.60f, faceTop + 0.05f, 0.53f, faceTop + 0.045f)
                c(0.46f, faceTop + 0.04f, 0.37f, 0.24f, 0.332f, 0.34f); close()
            }
            drawPath(fringe, Brush.verticalGradient(listOf(hairLight, hairDark), h * hairTop, h * 0.30f))
            val strand = Stroke(w * 0.005f, cap = StrokeCap.Round)
            drawPath(Path().apply { m(0.40f, 0.17f); q(0.46f, hairTop + 0.03f, 0.55f, hairTop + 0.035f) }, hairLight.copy(alpha = 0.7f), style = strand)
            drawPath(Path().apply { m(0.56f, 0.15f); q(0.63f, 0.17f, 0.655f, 0.25f) }, hairLight.copy(alpha = 0.6f), style = strand)

            // Eyebrows: arched, round-ended strokes.
            val brow = Stroke(w * 0.010f, cap = StrokeCap.Round)
            drawPath(Path().apply { m(0.392f, eyeY - 0.033f); q(0.43f, eyeY - 0.052f, 0.468f, eyeY - 0.040f) }, hairLight, style = brow)
            drawPath(Path().apply { m(0.532f, eyeY - 0.040f); q(0.57f, eyeY - 0.052f, 0.608f, eyeY - 0.033f) }, hairLight, style = brow)

            // Eyes.
            for (ex in listOf(0.4325f, 0.5675f)) {
                if (look.eyesClosed) {
                    drawPath(Path().apply { m(ex - 0.032f, eyeY); q(ex, eyeY + 0.016f, ex + 0.032f, eyeY) }, ink, style = Stroke(w * 0.006f, cap = StrokeCap.Round))
                    for (dx in listOf(-0.018f, 0f, 0.018f))
                        drawLine(ink, o(ex + dx, eyeY + 0.008f), o(ex + dx * 1.2f, eyeY + 0.018f), w * 0.004f, cap = StrokeCap.Round)
                } else {
                    val eye = Path().apply {
                        m(ex - 0.034f, eyeY); q(ex, eyeY - 0.03f, ex + 0.034f, eyeY); q(ex, eyeY + 0.022f, ex - 0.034f, eyeY); close()
                    }
                    drawPath(eye, Color(0xFFF8F4F0))
                    clipPath(eye) {
                        drawCircle(Color(0xFF6B4630), w * 0.014f, o(ex, eyeY - 0.002f))
                        drawCircle(Color(0xFF1C1410), w * 0.0065f, o(ex, eyeY - 0.002f))
                        drawCircle(Color.White, w * 0.0032f, o(ex + 0.005f, eyeY - 0.007f))
                    }
                    drawPath(Path().apply { m(ex - 0.036f, eyeY + 0.001f); q(ex, eyeY - 0.032f, ex + 0.036f, eyeY + 0.001f) }, ink, style = Stroke(w * 0.006f, cap = StrokeCap.Round))
                    drawPath(Path().apply { m(ex - 0.026f, eyeY + 0.008f); q(ex, eyeY + 0.02f, ex + 0.026f, eyeY + 0.008f) }, skinShade, style = Stroke(w * 0.003f, cap = StrokeCap.Round))
                }
            }

            // Nose: bridge line, soft tip shading, nostrils.
            drawPath(Path().apply { m(0.512f, eyeY + 0.055f); q(0.518f, eyeY + 0.08f, 0.522f, eyeY + 0.096f) }, skinShade.copy(alpha = 0.6f), style = Stroke(w * 0.005f, cap = StrokeCap.Round))
            drawOval(skinShade.copy(alpha = 0.35f), o(0.475f, eyeY + 0.088f), Size(w * 0.05f, h * 0.028f))
            for (nx in listOf(0.485f, 0.515f)) drawOval(skinShade, o(nx - 0.009f, eyeY + 0.104f), Size(w * 0.018f, h * 0.009f))

            // Mouth.
            val my = 0.595f
            when {
                look.teeth -> {
                    val open = Path().apply { m(0.438f, my - 0.008f); q(0.5f, my + 0.002f, 0.562f, my - 0.008f); q(0.5f, my + 0.065f, 0.438f, my - 0.008f); close() }
                    drawPath(open, lipDark)
                    clipPath(open) { drawRect(Color.White, o(0.43f, my - 0.01f), Size(w * 0.14f, h * 0.022f)) }
                    drawPath(open, lip, style = Stroke(w * 0.006f))
                }
                look.smile -> {
                    drawPath(Path().apply { m(0.448f, my - 0.008f); q(0.5f, my + 0.022f, 0.552f, my - 0.008f) }, lipDark, style = Stroke(w * 0.006f, cap = StrokeCap.Round))
                    drawPath(Path().apply { m(0.468f, my + 0.012f); q(0.5f, my + 0.026f, 0.532f, my + 0.012f) }, lip, style = Stroke(w * 0.008f, cap = StrokeCap.Round))
                }
                else -> {
                    drawPath(Path().apply { m(0.456f, my); q(0.478f, my - 0.012f, 0.5f, my - 0.006f); q(0.522f, my - 0.012f, 0.544f, my); q(0.5f, my + 0.004f, 0.456f, my); close() }, lip)
                    drawPath(Path().apply { m(0.462f, my + 0.002f); q(0.5f, my + 0.026f, 0.538f, my + 0.002f); close() }, lip.copy(alpha = 0.85f))
                    drawPath(Path().apply { m(0.454f, my + 0.001f); q(0.5f, my + 0.006f, 0.546f, my + 0.001f) }, lipDark, style = Stroke(w * 0.004f, cap = StrokeCap.Round))
                }
            }

            // Accessories.
            if (look.hairOverEyes) {
                val lock = Path().apply { m(0.36f, 0.20f); c(0.33f, 0.30f, 0.37f, eyeY + 0.03f, 0.47f, eyeY + 0.045f); c(0.49f, 0.33f, 0.48f, 0.24f, 0.46f, 0.18f); close() }
                drawPath(lock, Brush.verticalGradient(listOf(hairLight, hairDark), h * 0.18f, h * (eyeY + 0.04f)))
            }
            if (look.glasses) {
                val frame = Stroke(w * 0.008f)
                for (ex in listOf(0.4325f, 0.5675f))
                    drawRoundRect(ink, o(ex - 0.048f, eyeY - 0.034f), Size(w * 0.096f, h * 0.066f), CornerRadius(w * 0.022f), style = frame)
                drawLine(ink, o(0.4805f, eyeY - 0.012f), o(0.5195f, eyeY - 0.012f), w * 0.008f)
                drawLine(ink, o(0.3845f, eyeY - 0.015f), o(0.336f, eyeY - 0.005f), w * 0.007f)
                drawLine(ink, o(0.6155f, eyeY - 0.015f), o(0.664f, eyeY - 0.005f), w * 0.007f)
            }
            if (look.hat) {
                val hat = Color(0xFF7A3E3E)
                drawArc(hat, 180f, 180f, true, o(0.30f, hairTop - 0.04f), Size(w * 0.40f, h * 0.26f))
                drawRoundRect(hat, o(0.24f, hairTop + 0.085f), Size(w * 0.52f, h * 0.035f), CornerRadius(w * 0.02f))
            }
            if (look.headphones) {
                val hp = Color(0xFF333A45)
                drawArc(hp, 180f, 180f, false, o(0.29f, hairTop - 0.02f), Size(w * 0.42f, h * 0.44f), style = Stroke(w * 0.025f))
                drawRoundRect(hp, o(0.27f, 0.35f), Size(w * 0.07f, h * 0.12f), CornerRadius(w * 0.02f))
                drawRoundRect(hp, o(0.66f, 0.35f), Size(w * 0.07f, h * 0.12f), CornerRadius(w * 0.02f))
            }
        }
    }
    }
    }
}

/** Example diagram: the person in the photo (in the size's shape), dashed lines at the top of the hair and the chin,
 *  a head-height bracket on the left, and dimension lines. `ink` is the theme text colour. */
fun DrawScope.drawExampleDiagram(tm: TextMeasurer, ink: Color, spec: PhotoSpec) {
    val w = size.width
    val style = TextStyle(color = ink, fontSize = 13.sp)
    val dim = tm.measure(spec.sizeLabel, style)                          // width label
    val dimH = tm.measure(spec.heightLabel ?: spec.sizeLabel, style)     // height label
    // Photo (in the size's shape) plus the dimension line beneath it, centred in whatever space the frame has.
    val side = w * 0.66f
    val photoH = side; val photoW = side * spec.aspect
    val left = w * 0.20f + (side - photoW) / 2f
    val top = ((size.height - (photoH + w * 0.05f + dim.size.height / 2f)) / 2f).coerceAtLeast(w * 0.02f)
    val right = left + photoW; val bottom = top + photoH
    val thin = 1.dp.toPx(); val tick = w * 0.025f
    val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))

    inset(left, top, w - right, size.height - bottom) {
        drawExamplePerson(spec)
        drawFramingGuide(spec, ok = true)
    }
    drawRect(ink, Offset(left, top), Size(photoW, photoH), style = Stroke(thin))

    val hairY = top + photoH * spec.ovalTop
    val chinY = top + photoH * spec.chin
    for (y in listOf(hairY, chinY)) drawLine(ink.copy(alpha = 0.7f), Offset(left, y), Offset(right, y), thin, pathEffect = dash)

    val bx = left - w * 0.07f
    drawLine(ink, Offset(bx, hairY), Offset(bx, chinY), thin)
    drawLine(ink, Offset(bx - tick, hairY), Offset(bx + tick, hairY), thin)
    drawLine(ink, Offset(bx - tick, chinY), Offset(bx + tick, chinY), thin)
    val headText = tm.measure("Head: ${spec.headLabel}", style)
    val midY = (hairY + chinY) / 2f
    rotate(-90f, Offset(bx, midY)) {
        drawText(headText, topLeft = Offset(bx - headText.size.width / 2f, midY - headText.size.height - tick))
    }

    val dy = bottom + w * 0.05f
    val gapX = dim.size.width / 2f + w * 0.02f; val cx = (left + right) / 2f
    drawLine(ink, Offset(left, dy), Offset(cx - gapX, dy), thin)
    drawLine(ink, Offset(cx + gapX, dy), Offset(right, dy), thin)
    drawLine(ink, Offset(left, dy - tick), Offset(left, dy + tick), thin)
    drawLine(ink, Offset(right, dy - tick), Offset(right, dy + tick), thin)
    drawText(dim, topLeft = Offset(cx - dim.size.width / 2f, dy - dim.size.height / 2f))
    val dx = right + w * 0.05f
    val gapY = dimH.size.width / 2f + w * 0.02f; val cy = (top + bottom) / 2f
    drawLine(ink, Offset(dx, top), Offset(dx, cy - gapY), thin)
    drawLine(ink, Offset(dx, cy + gapY), Offset(dx, bottom), thin)
    drawLine(ink, Offset(dx - tick, top), Offset(dx + tick, top), thin)
    drawLine(ink, Offset(dx - tick, bottom), Offset(dx + tick, bottom), thin)
    rotate(-90f, Offset(dx, cy)) {
        drawText(dimH, topLeft = Offset(dx - dimH.size.width / 2f, cy - dimH.size.height / 2f))
    }
}
