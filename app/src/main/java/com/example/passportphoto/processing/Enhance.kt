package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Optional "Enhance photo". It fixes the conditions the photo was taken in, never the person:
// brightness and colour cast for the whole photo, shadows and shine on the face, camera grain, and slight softness.
// No skin smoothing, reshaping or retouching: grain is removed only up to the grain level measured in this photo, so
// real texture (pores, stubble, wrinkles) is larger than what gets removed and stays. Skin tone is never pushed towards
// a target: the face is only evened out towards its own brighter side.

enum class EnhanceLevel(val label: String, val amount: Float) {
    LIGHT("Light", 0.5f), MEDIUM("Medium", 0.8f), STRONG("Strong", 1f)
}

/** The enhanced photo, and whether shadows on the face were lightened noticeably (so the app can say so). */
class Enhanced(val bitmap: Bitmap, val shadowsLifted: Boolean)

suspend fun enhancePhoto(c: Bitmap, level: EnhanceLevel): Enhanced = enhancePixels(c, level, largestFace(c)?.boundingBox)

/** `face`: the face box in `c`'s pixels, or null to skip the face steps (shadows and shine). */
fun enhancePixels(c: Bitmap, level: EnhanceLevel, face: Rect?): Enhanced {
    val a = level.amount
    val w = c.width; val h = c.height
    val px = IntArray(w * h); c.getPixels(px, 0, w, 0, 0, w, h)

    // 0. Camera grain, before anything brightens it. Measured on this photo; a clean photo is left as it is.
    val noise = estimateNoise(px, w, h)
    reduceNoise(px, w, h, noise, a)

    // 1. Whole photo: brightness from the highlights, colour from the near-grey wall (see globalCorrection).
    val (gain, kr, kg, kb) = globalCorrection(c)
    val mr = 1f + (gain * kr - 1f) * a; val mg = 1f + (gain * kg - 1f) * a; val mb = 1f + (gain * kb - 1f) * a
    for (i in px.indices) {
        val p = px[i]
        px[i] = pack(AColor.red(p) * mr, AColor.green(p) * mg, AColor.blue(p) * mb)
    }

    var lifted = false
    if (face != null && face.width() > 8 && face.height() > 8) {
        // 2. Side lighting on the face. Work on a small, blurred brightness map so only broad light changes count,
        // not eyes, brows or freckles. Compare each point with its mirror image across the middle of the face and lift
        // only the darker side, towards the brighter one. A face's natural shading (cheeks, jaw, around the nose) is the
        // same on both sides, so it stays; only uneven light is evened out. Inside an ellipse around the face only, and
        // only where the darker side is still a mid-tone, so hair, a beard or nostrils next to skin stay as they are.
        val sw = 200.coerceAtMost(w); val sh = max(1, (h.toLong() * sw / w).toInt())
        val small = Bitmap.createScaledBitmap(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), sw, sh, true)
        val sp = IntArray(sw * sh); small.getPixels(sp, 0, sw, 0, 0, sw, sh)
        var base = FloatArray(sw * sh) { lum(sp[it]) / 255f }
        val k = sw.toFloat() / w
        val rad = max(2, (face.width() * k * 0.12f).roundToInt())
        val count = boxSum(FloatArray(sw * sh) { 1f }, sw, sh, rad)
        repeat(3) { val s = boxSum(base, sw, sh, rad); base = FloatArray(s.size) { s[it] / count[it] } }

        val cx = face.exactCenterX() * k; val cy = face.exactCenterY() * k
        val rx = face.width() * k * 0.55f; val ry = face.height() * k * 0.58f
        val fTop = face.top * k; val fH = face.height() * k
        fun ellipse(x: Float, y: Float): Float { val dx = (x - cx) / rx; val dy = (y - cy) / ry; return dx * dx + dy * dy }
        if (rx >= 4f && ry >= 4f) {
            val gainMap = FloatArray(sw * sh); val faceMap = FloatArray(sw * sh)
            var faceCells = 0; var liftedCells = 0
            for (y in 0 until sh) for (x in 0 until sw) {
                val i = y * sw + x
                // Fade in below the upper forehead, where a fringe or side parting often lies: hair there isn't a shadow.
                val belowFringe = smooth(fTop + fH * 0.15f, fTop + fH * 0.30f, y.toFloat())
                val inFace = (1f - smooth(0.7f, 1f, ellipse(x.toFloat(), y.toFloat()))) * belowFringe
                val b = base[i]
                val mx = (2f * cx - x).roundToInt().coerceIn(0, sw - 1)
                val other = base[y * sw + mx]                         // the same point on the other side of the face
                val midTone = smooth(0.25f * other, 0.5f * other, b)
                val lift = a * max(0f, other - b) * midTone * inFace   // Strong evens fully; never past the brighter side
                val g = ((b + lift) / max(b, 0.02f)).coerceAtMost(2.2f)
                gainMap[i] = g; faceMap[i] = inFace
                if (inFace > 0.5f) { faceCells++; if (g > 1.08f) liftedCells++ }
            }
            lifted = faceCells > 0 && liftedCells > faceCells * 0.05f

            // 3. Apply at full size, and soften shine (bright spots) on the face only, so a white background stays white.
            val knee = 0.86f * 255f
            val fx = (sw - 1f) / max(1, w - 1); val fy = (sh - 1f) / max(1, h - 1)
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val gx = x * fx; val gy = y * fy
                val g = bilinear(gainMap, sw, sh, gx, gy); val f = bilinear(faceMap, sw, sh, gx, gy)
                if (g <= 1.001f && f <= 0.001f) continue
                val p = px[i]
                var r = AColor.red(p) * g; var gr = AColor.green(p) * g; var bl = AColor.blue(p) * g
                val y0 = 0.2126f * r + 0.7152f * gr + 0.0722f * bl
                if (f > 0f && y0 > knee) {
                    val s = (knee + (y0 - knee) * (1f - 0.8f * a * f)) / y0
                    r *= s; gr *= s; bl *= s
                }
                px[i] = pack(r, gr, bl)
            }
        }
    }
    // 4. Gentle contrast for the whole photo: an S-curve on brightness that keeps black and white where they are, and
    // pivots on the face's own average brightness so skin keeps its tone. Pivoting on mid-grey would make light skin
    // lighter and dark skin darker.
    val pivot = if (face != null && face.width() > 8 && face.height() > 8) {
        var sum = 0f; var cnt = 0
        val x0 = (face.left + face.width() * 0.25f).toInt().coerceIn(0, w - 1); val x1 = (face.right - face.width() * 0.25f).toInt().coerceIn(x0, w - 1)
        val y0 = (face.top + face.height() * 0.3f).toInt().coerceIn(0, h - 1); val y1 = (face.bottom - face.height() * 0.2f).toInt().coerceIn(y0, h - 1)
        for (y in y0..y1 step 2) for (x in x0..x1 step 2) { sum += lum(px[y * w + x]); cnt++ }
        (sum / max(1, cnt) / 255f).coerceIn(0.15f, 0.85f)
    } else 0.5f
    val boost = 0.35f * a
    for (i in px.indices) {
        val p = px[i]
        val y = lum(p) / 255f
        if (y <= 0.002f || y >= 0.998f) continue
        val yc = y + boost * (y - pivot) * y * (1f - y) * 4f
        val k = yc / y
        px[i] = pack(AColor.red(p) * k, AColor.green(p) * k, AColor.blue(p) * k)
    }
    // 5. Slight sharpening, last. Grain-sized differences are skipped so leftover grain isn't sharpened.
    sharpen(px, w, h, noise, a)
    return Enhanced(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), lifted)
}

/**
 * Standard deviation of the photo's grain in brightness levels (0–255), from the median response of a filter that
 * ignores smooth shading (Immerkær's mask). The median keeps edges and texture from counting as grain.
 */
internal fun estimateNoise(px: IntArray, w: Int, h: Int): Float {
    if (w < 3 || h < 3) return 0f
    val step = max(1, (w.toLong() * h / 200_000L).toInt().let { kotlin.math.sqrt(it.toDouble()).toInt() })
    val r = ArrayList<Float>()
    var y = 1
    while (y < h - 1) {
        var x = 1
        while (x < w - 1) {
            fun l(dx: Int, dy: Int) = lum(px[(y + dy) * w + x + dx])
            // Skip near-white and near-black spots: clipping there hides the grain (a blown-out wall, for example).
            val c0 = l(0, 0); if (c0 > 245f || c0 < 10f) { x += step; continue }
            val v = (l(-1, -1) + l(1, -1) + l(-1, 1) + l(1, 1)) - 2f * (l(0, -1) + l(-1, 0) + l(1, 0) + l(0, 1)) + 4f * l(0, 0)
            r += kotlin.math.abs(v)
            x += step
        }
        y += step
    }
    if (r.size < 100) return 0f
    r.sort()
    return r[r.size / 2] / (0.6745f * 6f)   // the mask's weights square-sum to 36, so grain shows up 6× as strong
}

/**
 * Grain reduction that keeps detail: each pixel is averaged only with the neighbours (5 × 5) whose brightness is within
 * the grain range of its own, so anything that stands out from the grain, like an edge, an eyelash or a freckle, isn't
 * blurred. Colour speckle is averaged a little more widely, since it carries no detail. Nothing happens when the photo
 * has almost no grain.
 */
internal fun reduceNoise(px: IntArray, w: Int, h: Int, noise: Float, a: Float) {
    // Grain under about 1.5 levels isn't visible (clean phone photos measure about 1), so fade in from there.
    val a = a * smooth(1.5f, 3f, noise)
    if (a <= 0f || w < 5 || h < 5) return
    val tl = 2.5f * noise; val tc = 5f * noise
    val ys = FloatArray(w * h) { lum(px[it]) }
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x; val p = px[i]; val y0 = ys[i]
        var sy = 0f; var ny = 0; var scb = 0f; var scr = 0f; var nc = 0
        for (dy in -2..2) {
            val yy = y + dy; if (yy < 0 || yy >= h) continue
            for (dx in -2..2) {
                val xx = x + dx; if (xx < 0 || xx >= w) continue
                val j = yy * w + xx; val d = kotlin.math.abs(ys[j] - y0)
                if (d <= tl) { sy += ys[j]; ny++ }
                if (d <= tc) { val q = px[j]; scb += AColor.blue(q) - ys[j]; scr += AColor.red(q) - ys[j]; nc++ }
            }
        }
        val yN = y0 + a * (sy / ny - y0)
        val cb0 = AColor.blue(p) - y0; val cr0 = AColor.red(p) - y0
        val cb = cb0 + a * (scb / nc - cb0); val cr = cr0 + a * (scr / nc - cr0)
        // Back to RGB with the same luma weights: green is whatever keeps the brightness at yN.
        val r = yN + cr; val b = yN + cb
        val g = (yN - 0.2126f * r - 0.0722f * b) / 0.7152f
        out[i] = AColor.rgb(r.roundToInt().coerceIn(0, 255), g.roundToInt().coerceIn(0, 255), b.roundToInt().coerceIn(0, 255))
    }
    out.copyInto(px)
}

/**
 * Unsharp mask on brightness with a small radius. Differences up to the grain level are left out, and each change is
 * capped so dark/light edges don't get halos.
 */
internal fun sharpen(px: IntArray, w: Int, h: Int, noise: Float, a: Float) {
    if (w < 3 || h < 3) return
    val amount = 0.7f * a; val skip = 1.5f * noise + 1f; val cap = 14f
    val ys = FloatArray(w * h) { lum(px[it]) }
    val tmp = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {            // 1-2-1 blur, across then down
        val l = ys[y * w + max(0, x - 1)]; val r = ys[y * w + min(w - 1, x + 1)]
        tmp[y * w + x] = (l + 2f * ys[y * w + x] + r) / 4f
    }
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        val blur = (tmp[max(0, y - 1) * w + x] + 2f * tmp[i] + tmp[min(h - 1, y + 1) * w + x]) / 4f
        val d = ys[i] - blur
        val e = kotlin.math.sign(d) * max(0f, kotlin.math.abs(d) - skip)
        if (e == 0f) continue
        val add = (amount * e).coerceIn(-cap, cap)
        val p = px[i]
        px[i] = pack(AColor.red(p) + add, AColor.green(p) + add, AColor.blue(p) + add)
    }
}

/**
 * Brightness gain and per-channel colour gains for the whole photo. Brightness comes from the highlights (98th
 * percentile to 250, at most 15% brighter, or 45% for an underexposed photo) and colour from the near-grey pixels along the top and sides, which should
 * be neutral (at most 12% per channel). Neither looks at the face.
 */
private fun globalCorrection(c: Bitmap): FloatArray {
    val n = 160
    val t = Bitmap.createScaledBitmap(c, n, n, true)
    val px = IntArray(n * n); t.getPixels(px, 0, n, 0, 0, n, n)
    val bright = FloatArray(n * n) { lum(px[it]) }.sortedArray()[(n * n * 0.98f).toInt()]
    // Brighten at most 15%, enough for a slightly dim photo without washing out the face. Only when the whole photo is
    // clearly underexposed (even its brightest parts are dark) does the limit rise, up to 45%. Turning a grey wall white
    // is the White background option's job, not this one's.
    val cap = 1.15f + 0.30f * (1f - smooth(160f, 200f, bright))
    val gain = (250f / max(1f, bright)).coerceIn(1f, cap)
    var r = 0f; var g = 0f; var b = 0f; var count = 0; var total = 0
    for (y in 0 until n) for (x in 0 until n) if (y < n * 0.12 || x < n * 0.08 || x > n * 0.92) {
        total++
        val p = px[y * n + x]; val pr = AColor.red(p); val pg = AColor.green(p); val pb = AColor.blue(p)
        val hi = max(pr, max(pg, pb)); val lo = min(pr, min(pg, pb))
        if (hi in 90..252 && (hi - lo) < hi * 0.25f) { r += pr; g += pg; b += pb; count++ }
    }
    if (count <= total * 0.3f) return floatArrayOf(gain, 1f, 1f, 1f)
    val grey = 0.2126f * r + 0.7152f * g + 0.0722f * b
    return floatArrayOf(gain, (grey / r).coerceIn(0.88f, 1.12f), (grey / g).coerceIn(0.88f, 1.12f), (grey / b).coerceIn(0.88f, 1.12f))
}

private fun lum(p: Int) = 0.2126f * AColor.red(p) + 0.7152f * AColor.green(p) + 0.0722f * AColor.blue(p)

/** Opaque colour from channel values; if one would clip, scale all three down so the hue doesn't shift. */
private fun pack(r: Float, g: Float, b: Float): Int {
    val m = max(r, max(g, b)); val s = if (m > 255f) 255f / m else 1f
    return AColor.rgb((r * s).roundToInt().coerceIn(0, 255), (g * s).roundToInt().coerceIn(0, 255), (b * s).roundToInt().coerceIn(0, 255))
}

private fun smooth(e0: Float, e1: Float, x: Float): Float {
    val t = ((x - e0) / max(1e-6f, e1 - e0)).coerceIn(0f, 1f); return t * t * (3f - 2f * t)
}

private fun bilinear(m: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
    val x0 = x.toInt().coerceIn(0, w - 1); val y0 = y.toInt().coerceIn(0, h - 1)
    val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
    val tx = x - x0; val ty = y - y0
    val top = m[y0 * w + x0] * (1 - tx) + m[y0 * w + x1] * tx
    val bot = m[y1 * w + x0] * (1 - tx) + m[y1 * w + x1] * tx
    return top * (1 - ty) + bot * ty
}
