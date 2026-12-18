package com.example.passportphoto.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.passportphoto.model.Look
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.US_PASSPORT
import com.example.passportphoto.processing.Status
import kotlin.math.roundToInt

object Guide {
    val headColor = Color(0xFFFFC53D)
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

    // Face outline in human proportions: wide forehead and cheekbones, a jaw that turns at the angle, a broad rounded chin.
    val face = Path().apply {
        m(0.5f, faceTop)
        c(0.605f, faceTop, 0.668f, 0.235f, 0.67f, 0.35f)
        c(0.672f, 0.46f, 0.662f, 0.55f, 0.63f, 0.61f)
        c(0.60f, 0.665f, 0.56f, chin, 0.5f, chin)
        c(0.44f, chin, 0.40f, 0.665f, 0.37f, 0.61f)
        c(0.338f, 0.55f, 0.328f, 0.46f, 0.33f, 0.35f)
        c(0.332f, 0.235f, 0.395f, faceTop, 0.5f, faceTop)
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
            m(0.06f, 1.6f); l(0.06f, 0.93f)
            c(0.09f, 0.84f, 0.24f, 0.80f, 0.40f, 0.785f)
            l(0.60f, 0.785f)
            c(0.76f, 0.80f, 0.91f, 0.84f, 0.94f, 0.93f)
            l(0.94f, 1.6f); close()
        }
        drawPath(shirt, Brush.verticalGradient(listOf(shirtLight, shirtDark), h * 0.78f, h))
        if (look.whiteShirt) drawPath(shirt, Color(0xFFCFCFCF), style = Stroke(w * 0.006f))
        // Neck, with a shadow under the jaw.
        val neck = Path().apply {
            m(0.43f, 0.60f); l(0.57f, 0.60f)
            c(0.57f, 0.70f, 0.585f, 0.765f, 0.61f, 0.80f)
            q(0.5f, 0.845f, 0.39f, 0.80f)
            c(0.415f, 0.765f, 0.43f, 0.70f, 0.43f, 0.60f); close()
        }
        drawPath(neck, skinShade)
        clipPath(neck) {
            // Rounded neck: darker at the sides, shadow under the jaw.
            drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.18f), 0.35f to Color.Transparent, 0.65f to Color.Transparent,
                1f to Color.Black.copy(alpha = 0.18f), startX = w * 0.42f, endX = w * 0.58f))
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent), h * (chin - 0.01f), h * (chin + 0.06f)))
        }
        // Shirt shading: rounder at the shoulders, folds below the collar.
        clipPath(shirt) {
            drawRect(Brush.horizontalGradient(0f to Color.Black.copy(alpha = 0.22f), 0.25f to Color.Transparent, 0.75f to Color.Transparent,
                1f to Color.Black.copy(alpha = 0.22f), startX = w * 0.06f, endX = w * 0.94f))
            val fold = Stroke(w * 0.005f, cap = StrokeCap.Round)
            drawPath(Path().apply { m(0.36f, 0.86f); q(0.38f, 0.92f, 0.35f, 1f) }, shirtDark.copy(alpha = 0.6f), style = fold)
            drawPath(Path().apply { m(0.64f, 0.86f); q(0.62f, 0.92f, 0.65f, 1f) }, shirtDark.copy(alpha = 0.6f), style = fold)
            drawPath(Path().apply { m(0.30f, 0.80f); q(0.25f, 0.84f, 0.22f, 0.92f) }, shirtLight.copy(alpha = 0.5f), style = fold)
            drawPath(Path().apply { m(0.70f, 0.80f); q(0.75f, 0.84f, 0.78f, 0.92f) }, shirtLight.copy(alpha = 0.5f), style = fold)
        }
        // Collar band, with a soft shadow where it meets the neck.
        drawPath(Path().apply { m(0.39f, 0.80f); q(0.5f, 0.86f, 0.61f, 0.80f) }, Color.Black.copy(alpha = 0.12f), style = Stroke(w * 0.022f, cap = StrokeCap.Round))
        drawPath(Path().apply { m(0.39f, 0.795f); q(0.5f, 0.855f, 0.61f, 0.795f) }, shirtDark, style = Stroke(w * 0.014f, cap = StrokeCap.Round))

        rotate(look.tilt, o(0.5f, chin)) {
            // Hair behind the head.
            val back = Path().apply {
                m(0.335f, 0.40f)
                c(0.295f, 0.36f, 0.282f, 0.26f, 0.312f, 0.195f)
                c(0.345f, 0.135f, 0.42f, hairTop, 0.5f, hairTop)
                c(0.58f, hairTop, 0.655f, 0.135f, 0.688f, 0.195f)
                c(0.718f, 0.26f, 0.705f, 0.36f, 0.665f, 0.40f)
                l(0.5f, 0.40f); close()
            }
            drawPath(back, Brush.verticalGradient(listOf(hairLight, hairDark), h * hairTop, h * 0.40f))

            // Ears, with a shaded bowl and a lighter rim.
            for ((x, dir) in listOf(0.334f to -1f, 0.666f to 1f)) {
                drawOval(skinShade, o(x - 0.026f, 0.355f), Size(w * 0.052f, h * 0.105f))
                drawOval(Color.Black.copy(alpha = 0.10f), o(x - 0.014f, 0.375f), Size(w * 0.028f, h * 0.06f))
                drawArc(skin, if (dir < 0) 100f else -80f, 160f, false,
                    o(x - 0.02f, 0.362f), Size(w * 0.04f, h * 0.09f), style = Stroke(w * 0.007f, cap = StrokeCap.Round))
            }

            // Face: base colour, then light and shade so it looks rounded, lit evenly from the front.
            drawPath(face, Brush.radialGradient(listOf(skinLight, skin, skinShade), o(0.5f, 0.38f), w * 0.24f))
            clipPath(face) {
                fun glow(c: Color, x: Float, y: Float, r: Float) =
                    drawCircle(Brush.radialGradient(listOf(c, c.copy(alpha = 0f)), o(x, y), w * r), w * r, o(x, y))
                drawRect(Brush.horizontalGradient(0f to skinShade, 0.2f to skinShade.copy(alpha = 0f), 0.8f to skinShade.copy(alpha = 0f),
                    1f to skinShade, startX = w * 0.332f, endX = w * 0.668f))
                glow(skinLight.copy(alpha = 0.9f), 0.5f, faceTop + 0.08f, 0.11f)                   // forehead
                for (x in listOf(0.415f, 0.585f)) {
                    glow(skinLight.copy(alpha = 0.55f), x, 0.465f, 0.055f)                       // cheekbones
                    glow(lip.copy(alpha = 0.16f), x - (0.5f - x) * 0.1f, 0.50f, 0.05f)          // a little colour in the cheeks
                    glow(skinShade.copy(alpha = 0.45f), if (x < 0.5f) 0.355f else 0.645f, 0.53f, 0.07f)   // under the cheekbones
                    glow(skinShade.copy(alpha = 0.40f), x + (0.5f - x) * 0.21f, eyeY - 0.004f, 0.05f)     // eye sockets
                }
                glow(skinLight.copy(alpha = 0.3f), 0.5f, chin - 0.035f, 0.045f)                  // chin
                drawRect(Brush.verticalGradient(listOf(skinShade.copy(alpha = 0f), skinShade.copy(alpha = 0.6f)), h * (chin - 0.07f), h * chin))
                drawRect(Brush.verticalGradient(listOf(hairDark.copy(alpha = 0.35f), Color.Transparent), h * (faceTop + 0.035f), h * (faceTop + 0.085f)))
            }
            if (look.shadow) clipPath(face) { drawRect(Color.Black.copy(alpha = 0.26f), o(0.5f, 0f), Size(w * 0.5f, h)) }

            // Hair over the forehead, parted on one side: strands and a band of shine.
            val fringe = Path().apply {
                m(0.332f, 0.34f)
                c(0.325f, 0.18f, 0.42f, hairTop + 0.015f, 0.52f, hairTop + 0.015f)
                c(0.63f, hairTop + 0.015f, 0.678f, 0.19f, 0.668f, 0.34f)
                c(0.655f, 0.26f, 0.625f, faceTop + 0.035f, 0.575f, faceTop + 0.03f)       // right temple up to the parting side
                c(0.535f, faceTop + 0.03f, 0.50f, faceTop + 0.07f, 0.455f, faceTop + 0.075f)  // a soft swept lock over the forehead
                c(0.41f, faceTop + 0.08f, 0.36f, 0.25f, 0.332f, 0.34f); close()
            }
            drawPath(fringe, Brush.verticalGradient(listOf(hairLight, hairDark), h * hairTop, h * 0.30f))
            clipPath(fringe) {
                drawPath(Path().apply { m(0.36f, 0.22f); q(0.5f, hairTop + 0.02f, 0.64f, 0.22f) },
                    hairLight.copy(alpha = 0.45f), style = Stroke(w * 0.035f, cap = StrokeCap.Round))
                val px = 0.465f; val py = hairTop + 0.02f                 // the parting
                val strand = Stroke(w * 0.0035f, cap = StrokeCap.Round)
                for ((k, t) in listOf(0.2f, 0.45f, 0.7f, 0.95f).withIndex()) {
                    // Left of the parting: sweep out and down towards the temple. Right: across the crown towards the far side.
                    drawPath(Path().apply { m(px - 0.01f, py + 0.01f * t); q(0.38f - 0.02f * t, 0.12f + 0.05f * t, 0.34f + 0.01f * t, 0.24f + 0.06f * t) },
                        hairLight.copy(alpha = 0.30f), style = strand)
                    drawPath(Path().apply { m(px + 0.01f, py + 0.008f * t); q(0.60f + 0.02f * t, 0.11f + 0.06f * t, 0.655f - 0.01f * t, 0.22f + 0.07f * t) },
                        (if (k % 2 == 0) hairLight.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.12f)), style = strand)
                }
            }

            // Eyebrows: tapered, thicker at the inner end.
            for (side in listOf(-1f, 1f)) {
                fun x(v: Float) = 0.5f + side * (0.5f - v)
                val brow = Path().apply {
                    m(x(0.468f), eyeY - 0.038f)
                    q(x(0.425f), eyeY - 0.052f, x(0.392f), eyeY - 0.033f)
                    q(x(0.425f), eyeY - 0.060f, x(0.47f), eyeY - 0.047f); close()
                }
                drawPath(brow, Brush.horizontalGradient(listOf(hairLight, hairDark), w * x(0.47f), w * x(0.39f)))
            }

            // Eyes: crease, white with a lid shadow, shaded iris, lash line with a small outer flick.
            for (ex in listOf(0.4325f, 0.5675f)) {
                val out = if (ex < 0.5f) -1f else 1f
                drawPath(Path().apply { m(ex - 0.03f, eyeY - 0.014f); q(ex, eyeY - 0.044f, ex + 0.03f, eyeY - 0.014f) },
                    skinShade, style = Stroke(w * 0.004f, cap = StrokeCap.Round))
                if (look.eyesClosed) {
                    drawPath(Path().apply { m(ex - 0.034f, eyeY); q(ex, eyeY + 0.016f, ex + 0.034f, eyeY) }, ink, style = Stroke(w * 0.007f, cap = StrokeCap.Round))
                    for (dx in listOf(-0.018f, 0f, 0.018f))
                        drawLine(ink, o(ex + dx, eyeY + 0.008f), o(ex + dx * 1.2f, eyeY + 0.018f), w * 0.004f, cap = StrokeCap.Round)
                } else {
                    val eye = Path().apply {
                        m(ex - 0.034f, eyeY); q(ex, eyeY - 0.03f, ex + 0.034f, eyeY); q(ex, eyeY + 0.022f, ex - 0.034f, eyeY); close()
                    }
                    drawPath(eye, Color(0xFFF6F0EA))
                    clipPath(eye) {
                        val c = o(ex, eyeY - 0.002f)
                        drawCircle(Brush.radialGradient(listOf(Color(0xFF9A6A45), Color(0xFF6B4630), Color(0xFF3A2416)), c, w * 0.015f), w * 0.015f, c)
                        drawCircle(Color(0xFF140E0A), w * 0.0065f, c)
                        drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.25f), Color.Transparent), h * (eyeY - 0.02f), h * (eyeY - 0.004f)))
                        drawCircle(Color.White.copy(alpha = 0.9f), w * 0.0034f, o(ex + 0.005f, eyeY - 0.008f))
                    }
                    drawPath(Path().apply { m(ex - 0.036f, eyeY + 0.001f); q(ex, eyeY - 0.033f, ex + 0.036f, eyeY + 0.001f) }, ink, style = Stroke(w * 0.0075f, cap = StrokeCap.Round))
                    drawLine(ink, o(ex + out * 0.034f, eyeY), o(ex + out * 0.039f, eyeY - 0.003f), w * 0.004f, cap = StrokeCap.Round)
                    drawPath(Path().apply { m(ex - 0.028f, eyeY + 0.008f); q(ex, eyeY + 0.021f, ex + 0.028f, eyeY + 0.008f) }, skinShade, style = Stroke(w * 0.003f, cap = StrokeCap.Round))
                }
            }

            // Nose, a little below the usual spot so the face has human thirds (eyes are fixed by the photo rules).
            val ny = eyeY + 0.02f
            // Nose: shaded sides, a highlight down the bridge and on the tip, nostril wings.
            for (side in listOf(-1f, 1f)) {
                fun x(v: Float) = 0.5f + side * v
                drawPath(Path().apply { m(x(0.03f), ny + 0.086f); q(x(0.038f), ny + 0.104f, x(0.016f), ny + 0.108f) },
                    skinShade, style = Stroke(w * 0.005f, cap = StrokeCap.Round))
            }
            drawLine(skinLight.copy(alpha = 0.35f), o(0.5f, ny + 0.04f), o(0.5f, ny + 0.078f), w * 0.012f, cap = StrokeCap.Round)
            drawOval(skinShade.copy(alpha = 0.35f), o(0.475f, ny + 0.09f), Size(w * 0.05f, h * 0.026f))
            drawCircle(skinLight.copy(alpha = 0.85f), w * 0.009f, o(0.5f, ny + 0.088f))
            for (nx in listOf(0.486f, 0.514f)) drawOval(Color(0xFF8A5A42), o(nx - 0.008f, ny + 0.104f), Size(w * 0.016f, h * 0.008f))

            // Philtrum, a soft shadow under the lower lip, then the mouth.
            val my = 0.57f                      // a third of the way from nose to chin
            for (px in listOf(0.492f, 0.508f))
                drawLine(skinShade.copy(alpha = 0.22f), o(px, my - 0.03f), o(px + (px - 0.5f) * 0.5f, my - 0.014f), w * 0.005f, cap = StrokeCap.Round)
            if (!look.teeth) drawOval(skinShade.copy(alpha = 0.40f), o(0.47f, my + 0.022f), Size(w * 0.06f, h * 0.014f))
            when {
                look.teeth -> {
                    val open = Path().apply { m(0.438f, my - 0.008f); q(0.5f, my + 0.002f, 0.562f, my - 0.008f); q(0.5f, my + 0.065f, 0.438f, my - 0.008f); close() }
                    drawPath(open, Color(0xFF5A2A26))
                    clipPath(open) { drawRect(Color(0xFFFBF8F2), o(0.43f, my - 0.01f), Size(w * 0.14f, h * 0.022f)) }
                    drawPath(open, lip, style = Stroke(w * 0.007f))
                }
                look.smile -> {
                    drawPath(Path().apply { m(0.448f, my - 0.008f); q(0.5f, my + 0.022f, 0.552f, my - 0.008f) }, lipDark, style = Stroke(w * 0.006f, cap = StrokeCap.Round))
                    drawPath(Path().apply { m(0.468f, my + 0.012f); q(0.5f, my + 0.026f, 0.532f, my + 0.012f) }, lip, style = Stroke(w * 0.009f, cap = StrokeCap.Round))
                    for (cx in listOf(0.446f, 0.554f)) drawCircle(skinShade.copy(alpha = 0.5f), w * 0.004f, o(cx, my - 0.01f))
                }
                else -> {
                    // Upper lip a shade darker than the lower one, which catches a little light.
                    drawPath(Path().apply { m(0.448f, my); q(0.475f, my - 0.014f, 0.5f, my - 0.007f); q(0.525f, my - 0.014f, 0.552f, my); q(0.5f, my + 0.004f, 0.448f, my); close() }, lipDark)
                    drawPath(Path().apply { m(0.456f, my + 0.002f); q(0.5f, my + 0.03f, 0.544f, my + 0.002f); close() },
                        Brush.verticalGradient(listOf(lip, lipDark), h * my, h * (my + 0.016f)))
                    drawLine(Color.White.copy(alpha = 0.3f), o(0.49f, my + 0.009f), o(0.51f, my + 0.009f), w * 0.004f, cap = StrokeCap.Round)
                    drawPath(Path().apply { m(0.446f, my + 0.001f); q(0.5f, my + 0.006f, 0.554f, my + 0.001f) }, Color(0xFF6E3530), style = Stroke(w * 0.004f, cap = StrokeCap.Round))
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

/**
 * R.drawable.example_photo: an AI-generated person, not a real one, on a white background. These are the top of the hair,
 * the chin and the middle of the face, as fractions of the image (from measureHead); measure again if the image changes.
 */
private object ExamplePhoto { const val TOP = 0.0415f; const val CHIN = 0.6126f; const val CENTER_X = 0.501f }

/** The example photo, scaled and placed so the hair and chin land where `spec` wants them. */
private fun DrawScope.drawExamplePhoto(photo: ImageBitmap, spec: PhotoSpec) = clipRect {
    drawRect(Color.White)
    val k = (spec.chin - spec.ovalTop) * size.height / ((ExamplePhoto.CHIN - ExamplePhoto.TOP) * photo.height)
    val w = photo.width * k; val h = photo.height * k
    translate(size.width / 2f - ExamplePhoto.CENTER_X * w, spec.chin * size.height - ExamplePhoto.CHIN * h) {
        drawImage(photo, dstSize = IntSize(w.roundToInt(), h.roundToInt()), filterQuality = FilterQuality.Medium)
    }
}

/** Example diagram: the example photo (in the size's shape), dashed lines at the top of the hair and the chin,
 *  a head-height bracket on the left, and dimension lines. `ink` is the theme text colour. */
fun DrawScope.drawExampleDiagram(tm: TextMeasurer, ink: Color, spec: PhotoSpec, photo: ImageBitmap) {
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
        drawExamplePhoto(photo, spec)
        clipRect { drawFramingGuide(spec, ok = true) }   // its shoulders are wider than the narrow sizes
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
