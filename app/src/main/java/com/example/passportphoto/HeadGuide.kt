package com.example.passportphoto

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.StrokeCap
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
data class HeadMeasure(val top: Float, val chin: Float, val eyes: Float) {
    val head get() = chin - top
    val eyesFromBottom get() = 1f - eyes
}

// Top of hair comes from the person cutout; chin and eyes from face detection. Runs on a ≤ 512 px copy for speed.
suspend fun measureHead(c: Bitmap): HeadMeasure? {
    val img = if (c.width > 512) Bitmap.createScaledBitmap(c, 512, 512, true) else c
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
    return HeadMeasure(refineHairTop(img, maskTop, bb), chin / h, eyes / h)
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
        pct < lo -> Check(Status.FIX, "Head too small ($pct%)", "Needs ${spec.headLabel}. Pinch to zoom in.", size)
        pct > hi -> Check(Status.FIX, "Head too large ($pct%)", "Needs ${spec.headLabel}. Pinch to zoom out.", size)
        pct <= lo + 2 || pct >= hi - 2 -> Check(Status.CHECK, "Head size $pct%: close to the limit", "Needs ${spec.headLabel}. Aim for the middle of the oval.", size)
        else -> Check(Status.PASS, "Head size $pct%", "Needs ${spec.headLabel}, chin to top of hair.", size)
    }
    val eye = (m.eyesFromBottom * 100).roundToInt()
    out += when {
        m.eyesFromBottom < spec.eyeMin -> Check(Status.FIX, "Eyes too low ($eye% from bottom)", "Needs ${spec.eyeLabel}. Drag the photo up.", size)
        m.eyesFromBottom > spec.eyeMax -> Check(Status.FIX, "Eyes too high ($eye% from bottom)", "Needs ${spec.eyeLabel}. Drag the photo down.", size)
        else -> Check(Status.PASS, "Eye height $eye% from bottom", "Needs ${spec.eyeLabel}.", size)
    }
    return out
}

/** Framing guide: one oval for the head. Hair top at its top edge and chin at its bottom gives a mid-range head
 *  with the eyes in range. Turns green once the measured photo passes. */
fun DrawScope.drawFramingGuide(spec: PhotoSpec, ok: Boolean = false) {
    val w = size.width; val h = size.height
    val top = h * spec.ovalTop
    drawOval(
        if (ok) Status.PASS.color else Guide.headColor, Offset(w * 0.29f, top), Size(w * 0.42f, h * spec.chin - top),
        style = Stroke(3.dp.toPx(), pathEffect = if (ok) null else PathEffect.dashPathEffect(floatArrayOf(24f, 16f)))
    )
}

/** The drawn example person, placed the way a passing photo should be. `look` switches on one mistake at a time
 *  for the guideline cards. */
fun DrawScope.drawExamplePerson(spec: PhotoSpec, look: Look = Look()) {
    val w = size.width; val h = size.height
    val skin = Color(0xFFE2B48C); val skinShade = Color(0xFFCC9A72)
    val hair = Color(0xFF3B2A20); val feature = Color(0xFF2B2B2B)
    val shirt = if (look.whiteShirt) Color(0xFFF7F7F7) else Color(0xFF5B7290)
    val hairTop = h * spec.ovalTop
    val chin = h * spec.chin
    val eyeY = h * (1f - (spec.eyeMin + spec.eyeMax) / 2f)   // middle of the allowed eye range
    val round = StrokeCap.Round
    val faceTop = h * 0.17f

    // Everything stays inside the photo square (shoulders would otherwise spill below it).
    clipRect {
    drawRect(Color.White)
    if (look.busyBackground) {
        drawRect(Color(0xFFD9D4CC))
        var y = 0f
        while (y < h) { drawRect(Color(0xFFB9B1A5), Offset(0f, y), Size(w, h * 0.025f)); y += h * 0.07f }
        drawRect(Color(0xFF8A7F70), Offset(w * 0.06f, 0f), Size(w * 0.03f, h))
    }

    withTransform({ if (look.closeUp) scale(1.45f, 1.45f, Offset(w * 0.5f, h * 0.42f)) }) {
        if (look.shadow) drawOval(Color.Black.copy(alpha = 0.18f), Offset(w * 0.40f, hairTop + h * 0.03f), Size(w * 0.44f, h * 0.62f))
        // Shoulders and neck.
        drawRoundRect(shirt, Offset(w * 0.10f, h * 0.80f), Size(w * 0.80f, h * 0.30f), CornerRadius(w * 0.18f))
        if (look.whiteShirt) drawRoundRect(Color(0xFFCFCFCF), Offset(w * 0.10f, h * 0.80f), Size(w * 0.80f, h * 0.30f), CornerRadius(w * 0.18f), style = Stroke(w * 0.006f))
        drawRect(skinShade, Offset(w * 0.44f, chin - h * 0.04f), Size(w * 0.12f, h * 0.15f))

        rotate(look.tilt, Offset(w * 0.5f, chin)) {
            // Hair behind the head, ears, face, hairline.
            drawOval(hair, Offset(w * 0.30f, hairTop), Size(w * 0.40f, h * 0.42f))
            drawOval(skinShade, Offset(w * 0.315f, h * 0.36f), Size(w * 0.05f, h * 0.10f))
            drawOval(skinShade, Offset(w * 0.635f, h * 0.36f), Size(w * 0.05f, h * 0.10f))
            drawOval(skin, Offset(w * 0.335f, faceTop), Size(w * 0.33f, chin - faceTop))
            if (look.shadow) drawArc(Color.Black.copy(alpha = 0.28f), -90f, 180f, true, Offset(w * 0.335f, faceTop), Size(w * 0.33f, chin - faceTop))
            drawArc(hair, 180f, 180f, true, Offset(w * 0.325f, hairTop + h * 0.02f), Size(w * 0.35f, h * 0.17f))

            // Brows and eyes.
            val bw = w * 0.010f
            drawLine(hair, Offset(w * 0.40f, eyeY - h * 0.04f), Offset(w * 0.46f, eyeY - h * 0.045f), bw, cap = round)
            drawLine(hair, Offset(w * 0.54f, eyeY - h * 0.045f), Offset(w * 0.60f, eyeY - h * 0.04f), bw, cap = round)
            for (ex in listOf(w * 0.4325f, w * 0.5675f)) {
                if (look.eyesClosed) {
                    drawArc(feature, 20f, 140f, false, Offset(ex - w * 0.028f, eyeY - h * 0.02f), Size(w * 0.056f, h * 0.03f), style = Stroke(w * 0.007f, cap = round))
                } else {
                    drawOval(Color.White, Offset(ex - w * 0.0275f, eyeY - h * 0.015f), Size(w * 0.055f, h * 0.03f))
                    drawCircle(feature, w * 0.012f, Offset(ex, eyeY))
                }
            }
            // Nose.
            drawLine(skinShade, Offset(w * 0.50f, eyeY + h * 0.03f), Offset(w * 0.49f, eyeY + h * 0.11f), w * 0.008f, cap = round)
            drawLine(skinShade, Offset(w * 0.48f, eyeY + h * 0.115f), Offset(w * 0.515f, eyeY + h * 0.115f), w * 0.008f, cap = round)
            // Mouth.
            val lip = Color(0xFFA0574F); val my = h * 0.61f
            when {
                look.teeth -> {
                    drawArc(lip, 0f, 180f, true, Offset(w * 0.435f, my - h * 0.03f), Size(w * 0.13f, h * 0.075f))
                    drawArc(Color.White, 0f, 180f, true, Offset(w * 0.445f, my - h * 0.02f), Size(w * 0.11f, h * 0.045f))
                }
                look.smile -> drawArc(lip, 20f, 140f, false, Offset(w * 0.445f, my - h * 0.03f), Size(w * 0.11f, h * 0.05f), style = Stroke(w * 0.010f, cap = round))
                else -> drawLine(lip, Offset(w * 0.455f, my), Offset(w * 0.545f, my), w * 0.010f, cap = round)
            }

            // Accessories.
            if (look.hairOverEyes) drawOval(hair, Offset(w * 0.34f, faceTop + h * 0.02f), Size(w * 0.17f, eyeY - faceTop + h * 0.03f))
            if (look.glasses) {
                val g = Stroke(w * 0.008f)
                for (ex in listOf(w * 0.4325f, w * 0.5675f))
                    drawRoundRect(feature, Offset(ex - w * 0.045f, eyeY - h * 0.035f), Size(w * 0.09f, h * 0.065f), CornerRadius(w * 0.02f), style = g)
                drawLine(feature, Offset(w * 0.4775f, eyeY - h * 0.01f), Offset(w * 0.5225f, eyeY - h * 0.01f), w * 0.008f)
            }
            if (look.hat) {
                val hat = Color(0xFF7A3E3E)
                drawArc(hat, 180f, 180f, true, Offset(w * 0.30f, hairTop - h * 0.04f), Size(w * 0.40f, h * 0.26f))
                drawRoundRect(hat, Offset(w * 0.24f, hairTop + h * 0.085f), Size(w * 0.52f, h * 0.035f), CornerRadius(w * 0.02f))
            }
            if (look.headphones) {
                val hp = Color(0xFF333A45)
                drawArc(hp, 180f, 180f, false, Offset(w * 0.29f, hairTop - h * 0.02f), Size(w * 0.42f, h * 0.44f), style = Stroke(w * 0.025f))
                drawRoundRect(hp, Offset(w * 0.27f, h * 0.35f), Size(w * 0.07f, h * 0.12f), CornerRadius(w * 0.02f))
                drawRoundRect(hp, Offset(w * 0.66f, h * 0.35f), Size(w * 0.07f, h * 0.12f), CornerRadius(w * 0.02f))
            }
        }
    }    }
}

/** Example diagram: the person in the photo square, dashed lines at the top of the hair and the chin,
 *  a head-height bracket on the left, and dimension lines. `ink` is the theme text colour. */
fun DrawScope.drawExampleDiagram(tm: TextMeasurer, ink: Color, spec: PhotoSpec) {
    val w = size.width
    val style = TextStyle(color = ink, fontSize = 13.sp)
    val dim = tm.measure(spec.sizeLabel, style)
    // Photo plus the dimension line beneath it, centred vertically in whatever height the frame has.
    val side = w * 0.66f; val left = w * 0.20f
    val top = ((size.height - (side + w * 0.05f + dim.size.height / 2f)) / 2f).coerceAtLeast(w * 0.02f)
    val right = left + side; val bottom = top + side
    val thin = 1.dp.toPx(); val tick = w * 0.025f
    val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))

    inset(left, top, w - right, size.height - bottom) {
        drawExamplePerson(spec)
        drawFramingGuide(spec, ok = true)
    }
    drawRect(ink, Offset(left, top), Size(side, side), style = Stroke(thin))

    val hairY = top + side * spec.ovalTop
    val chinY = top + side * spec.chin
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
    val gapY = dim.size.width / 2f + w * 0.02f; val cy = (top + bottom) / 2f
    drawLine(ink, Offset(dx, top), Offset(dx, cy - gapY), thin)
    drawLine(ink, Offset(dx, cy + gapY), Offset(dx, bottom), thin)
    drawLine(ink, Offset(dx - tick, top), Offset(dx + tick, top), thin)
    drawLine(ink, Offset(dx - tick, bottom), Offset(dx + tick, bottom), thin)
    rotate(-90f, Offset(dx, cy)) {
        drawText(dim, topLeft = Offset(dx - dim.size.width / 2f, cy - dim.size.height / 2f))
    }
}
