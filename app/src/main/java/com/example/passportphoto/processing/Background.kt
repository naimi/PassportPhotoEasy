package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.suspendCancellableCoroutine

// Optional: keeps the person, fills everything else with white. Only runs if the user turns it on.
// Person-probability mask from ML Kit selfie segmentation (largest region only), with its width and height.
suspend fun personMask(src: Bitmap): Triple<FloatArray, Int, Int> {
    val seg = Segmentation.getClient(
        SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build()
    )
    try {
        val m = suspendCancellableCoroutine { cont ->
            seg.process(InputImage.fromBitmap(src, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        val buf = m.buffer; buf.rewind()
        val mask = FloatArray(m.width * m.height) { buf.float }
        keepLargestRegion(mask, m.width, m.height)
        return Triple(mask, m.width, m.height)
    } finally { seg.close() }
}

/** Which model outlines the person. SUBJECT falls back to SELFIE if its model isn't downloaded yet. */
enum class SegEngine { SELFIE, SUBJECT }

class NoFaceException : Exception("No face found")

// Full-resolution person mask from ML Kit Subject Segmentation (model downloaded by Google Play services).
// Returns null if the model isn't available yet or the result has an unexpected size, so callers can fall back.
suspend fun subjectMask(src: Bitmap): FloatArray? {
    val seg = SubjectSegmentation.getClient(SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build())
    return try {
        val res = suspendCancellableCoroutine { cont ->
            seg.process(InputImage.fromBitmap(src, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        val buf = res.foregroundConfidenceMask ?: return null
        buf.rewind()
        if (buf.remaining() != src.width * src.height) return null
        FloatArray(buf.remaining()) { buf.get() }
    } catch (e: Exception) { null } finally { seg.close() }
}

/**
 * Replace the background with white. `engine` picks the outline model; `refine` runs the extra cleanup steps
 * (hair matting, gaps between curls, colour-model cleanup) on top of it. Throws NoFaceException if there's no face.
 *
 * The app uses SUBJECT without refine: on the test photos (doors, cabinets, frames, curly and tied-back hair) its
 * full-resolution mask alone beat the selfie mask plus all the cleanup. If the subject model isn't downloaded yet,
 * it falls back to SELFIE with the cleanup.
 */
suspend fun placeOnWhite(src: Bitmap, engine: SegEngine = SegEngine.SELFIE, refine: Boolean = true): Bitmap {
    val rawFace = detectFace(src) ?: throw NoFaceException()
    run {
        val w = src.width; val h = src.height; val n = w * h
        val subject = if (engine == SegEngine.SUBJECT) subjectMask(src)?.also { keepLargestRegion(it, w, h) } else null
        val (mask, mw, mh) = if (subject != null) Triple(subject, w, h) else personMask(src)

        // 1. Upsample the coarse ML Kit mask to image size (bilinear).
        val ma = FloatArray(n)
        for (y in 0 until h) {
            val fy = y * (mh - 1f) / max(1f, h - 1f)
            val y0 = fy.toInt().coerceIn(0, mh - 1); val y1 = (y0 + 1).coerceIn(0, mh - 1); val dy = fy - y0
            for (x in 0 until w) {
                val fx = x * (mw - 1f) / max(1f, w - 1f)
                val x0 = fx.toInt().coerceIn(0, mw - 1); val x1 = (x0 + 1).coerceIn(0, mw - 1); val dx = fx - x0
                val v0 = mask[y0 * mw + x0] * (1f - dx) + mask[y0 * mw + x1] * dx
                val v1 = mask[y1 * mw + x0] * (1f - dx) + mask[y1 * mw + x1] * dx
                ma[y * w + x] = v0 * (1f - dy) + v1 * dy
            }
        }

        val px = IntArray(n); src.getPixels(px, 0, w, 0, 0, w, h)

        val r = FloatArray(n) { AColor.red(px[it]).toFloat() }
        val g = FloatArray(n) { AColor.green(px[it]).toFloat() }
        val b = FloatArray(n) { AColor.blue(px[it]).toFloat() }

        // Plain mode: use the mask as-is, blending each pixel towards white by (1 - mask).
        // Only with the full-resolution subject mask; the coarse selfie mask always needs the cleanup steps below.
        if (!refine && subject != null) {
            for (i in 0 until n) {
                val a = ma[i].coerceIn(0f, 1f); val k = 1f - a
                px[i] = AColor.rgb((r[i] * a + 255f * k).roundToInt(), (g[i] * a + 255f * k).roundToInt(), (b[i] * a + 255f * k).roundToInt())
            }
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }

        // 2. Uncertain band: the model's fuzzy zone plus a ring just outside the person,
        //    where frizzy strands the model missed usually live.
        val band = max(4, (w * 0.04f).roundToInt())
        val near = boxSum(FloatArray(n) { if (ma[it] >= 0.5f) 1f else 0f }, w, h, band)
        // Hair zone: colour matting only above the neck. Shoulders/clothing get the plain mask,
        // so textured clothes against a busy background don't get speckled.
        val rowW = IntArray(h) { y -> var c = 0; for (x in 0 until w) if (ma[y * w + x] >= 0.5f) c++; c }
        val top = rowW.indexOfFirst { it > 0 }.let { if (it < 0) 0 else it }
        var neckY = h
        run {
            var minW = Int.MAX_VALUE; var minY = -1
            for (y in (top + h * 0.15f).toInt() until (h * 0.95f).toInt()) if (rowW[y] in 1 until minW) { minW = rowW[y]; minY = y }
            // Only accept it as a neck if the body gets clearly wider below it.
            if (minY >= 0 && (minY until h).any { rowW[it] > minW * 1.4f }) neckY = minY
        }
        val fade = max(4f, h * 0.04f)
        val hairW = FloatArray(h) { y -> ((neckY + fade - y) / fade).coerceIn(0f, 1f) }

        // Global wall colour, used to tell "wall-like" pixels apart from the person.
        var wN = 0f; var wR = 0f; var wG = 0f; var wB = 0f
        for (i in 0 until n) if (ma[i] <= 0.05f) { wN++; wR += r[i]; wG += g[i]; wB += b[i] }
        if (wN > 0) { wR /= wN; wG /= wN; wB /= wN } else { wR = 255f; wG = 255f; wB = 255f }
        fun wallDist(i: Int): Float { val dr = r[i] - wR; val dg = g[i] - wG; val db = b[i] - wB; return sqrt(dr * dr + dg * dg + db * db) }

        // Hair colour, sampled from the top of the person (non-wall pixels only).
        var hN = 0f; var hR = 0f; var hG = 0f; var hB = 0f
        for (y in top until min(h, top + (h * 0.08f).toInt())) for (x in 0 until w) {
            val i = y * w + x
            if (ma[i] > 0.9f && wallDist(i) > 40f) { hN++; hR += r[i]; hG += g[i]; hB += b[i] }
        }
        val hasHair = hN > 0
        if (hasHair) { hR /= hN; hG /= hN; hB /= hN }

        // Face box: never colour-matte the face itself, even where skin is close to the wall colour.
        val face = rawFace.let {
            // Padded, not shrunk: the outer cheeks sit right next to the hair and must stay protected.
            val mx = it.width() * 0.1f; val my = it.height() * 0.05f
            android.graphics.RectF(it.left - mx, it.top.toFloat(), it.right + mx, it.bottom + my)
        }
        fun inFace(i: Int) = face.contains((i % w).toFloat(), (i / w).toFloat())

        // Wall showing through gaps *inside* curly hair: the model marks these as fully "person".
        // Treat confident-person pixels near the outline as uncertain too, so matting can whiten them.
        val inner = max(8, (w * 0.06f).roundToInt())
        val nearWall = boxSum(FloatArray(n) { if (ma[it] <= 0.05f) 1f else 0f }, w, h, inner)
        val unknown = BooleanArray(n) {
            (ma[it] < 0.9f && (ma[it] > 0.05f || near[it] > 0f)) ||
                (hasHair && ma[it] >= 0.9f && nearWall[it] > 0f && !inFace(it))
        }

        // 3. Local background / foreground colours (weighted box means).
        val cr = max(8, (w * 0.05f).roundToInt())
        fun localMean(wt: FloatArray): Array<FloatArray> {
            val sw = boxSum(wt, w, h, cr)
            val sr = boxSum(FloatArray(n) { r[it] * wt[it] }, w, h, cr)
            val sg = boxSum(FloatArray(n) { g[it] * wt[it] }, w, h, cr)
            val sb = boxSum(FloatArray(n) { b[it] * wt[it] }, w, h, cr)
            // Sum of squared colour, used to measure how textured the region is.
            val sq = boxSum(FloatArray(n) { (r[it] * r[it] + g[it] * g[it] + b[it] * b[it]) * wt[it] }, w, h, cr)
            return arrayOf(sw, sr, sg, sb, sq)
        }
        val ringArea = (2f * band + 1f) * (2f * band + 1f)
        // Foreground colour from confident-person pixels that don't look like wall (skips gaps between curls).
        val fg = localMean(FloatArray(n) { if (ma[it] > 0.9f && wallDist(it) > 40f) 1f else 0f })

        // Fallback alpha from the model alone, with a soft ramp.
        val alpha = FloatArray(n) { ((ma[it] - 0.15f) / 0.45f).coerceIn(0f, 1f) }
        for (i in 0 until n) if (!unknown[i]) alpha[i] = if (ma[i] >= 0.9f) 1f else if (ma[i] <= 0.05f) 0f else alpha[i]

        var bg = localMean(FloatArray(n) { if (ma[it] <= 0.05f) 1f else 0f })
        val bR = FloatArray(n); val bG = FloatArray(n); val bB = FloatArray(n)
        repeat(2) { pass ->
            // Global background fallback where no background is nearby.
            var gw = 0f; var gr = 0f; var gg = 0f; var gb = 0f
            for (i in 0 until n) if (alpha[i] < 0.05f) { gw++; gr += r[i]; gg += g[i]; gb += b[i] }
            val (dR, dG, dB) = if (gw > 0) Triple(gr / gw, gg / gw, gb / gw) else Triple(255f, 255f, 255f)
            for (i in 0 until n) {
                val sw = bg[0][i]
                if (sw >= 1f) { bR[i] = bg[1][i] / sw; bG[i] = bg[2][i] / sw; bB[i] = bg[3][i] / sw }
                else { bR[i] = dR; bG[i] = dG; bB[i] = dB }
            }
            // 4. Per-pixel colour matting in the uncertain band: I = a*F + (1-a)*B  ->  solve for a.
            for (i in 0 until n) {
                if (!unknown[i]) continue
                // Background texture (std-dev of colour). Blinds, frames, sun patches -> high.
                val sw = bg[0][i]
                val bgStd = if (sw >= 1f) sqrt(max(0f, bg[4][i] / sw - (bR[i] * bR[i] + bG[i] * bG[i] + bB[i] * bB[i]))) else 0f
                // Model-only alpha. On a busy background the model's soft edge drags in clutter,
                // so demand much higher confidence there (sharper, tighter cut).
                val soft = ((ma[i] - 0.15f) / 0.45f).coerceIn(0f, 1f)
                val strict = ((ma[i] - 0.55f) / 0.3f).coerceIn(0f, 1f)
                val busy = ((bgStd - 15f) / 25f).coerceIn(0f, 1f)
                val base = busy * strict + (1f - busy) * soft
                val fw = fg[0][i]
                if (fw < 1f) { alpha[i] = base; continue }
                val dr = fg[1][i] / fw - bR[i]; val dg = fg[2][i] / fw - bG[i]; val db = fg[3][i] / fw - bB[i]
                val d2 = dr * dr + dg * dg + db * db
                val dist = sqrt(d2)
                // Colour matting is only trusted where hair stands out clearly from a fairly plain background.
                val conf = ((dist - 15f - 1.5f * bgStd) / 35f).coerceIn(0f, 1f)
                val pr = r[i] - bR[i]; val pg = g[i] - bG[i]; val pb = b[i] - bB[i]
                val ca = if (d2 > 1f) ((pr * dr + pg * dg + pb * db) / d2).coerceIn(0f, 1f) else base
                // Pixel must lie near the line between background and hair colour; otherwise it's
                // some other object (window slat, frame edge), not a hair/wall mix.
                val er = pr - ca * dr; val eg = pg - ca * dg; val eb = pb - ca * db
                val resid = sqrt(er * er + eg * eg + eb * eb)
                val fit = (1f - (resid - 12f) / max(20f, 0.5f * dist)).coerceIn(0f, 1f)
                var cleaned = if (ma[i] >= 0.9f) {
                    // Inside the model's mask: only remove pixels that clearly look like wall (or a
                    // wall/hair mix). Anything off that line is some other part of the person, so keep it.
                    // Skin can sit on that hair–wall line too (light skin ≈ brown hair mixed with grey wall),
                    // but it is warmer than the wall. Never whiten pixels noticeably warmer than the wall.
                    val warm = ((r[i] - b[i]) - (wR - wB) - 10f) / 20f
                    max(1f - ((0.9f - ca) / 0.8f).coerceIn(0f, 1f) * fit, warm.coerceIn(0f, 1f))
                } else {
                    // Kill faint noise in the wall, keep real strands.
                    ((ca - 0.1f) / 0.9f).coerceIn(0f, 1f) * fit
                }
                // Outside the model's mask, fade out smoothly towards the outer edge of the ring
                // instead of stopping at a hard boundary.
                if (ma[i] <= 0.05f) cleaned *= (near[i] / ringArea / 0.3f).coerceIn(0f, 1f)
                // Hair zone: above the neck, or anywhere the nearby foreground is hair-coloured
                // (long hair hanging beside the neck and shoulders). Clothing keeps the plain mask.
                val fr = fg[1][i] / fw; val fgc = fg[2][i] / fw; val fb = fg[3][i] / fw
                val hairLike = if (hasHair) {
                    val d = sqrt((fr - hR) * (fr - hR) + (fgc - hG) * (fgc - hG) + (fb - hB) * (fb - hB))
                    (1f - (d - 30f) / 50f).coerceIn(0f, 1f)
                } else 0f
                val hw = max(hairW[i / w], hairLike)
                alpha[i] = hw * (conf * cleaned + (1f - conf) * base) + (1f - hw) * base
            }
            // Second pass: re-estimate background excluding pixels now known to be hair.
            if (pass == 0) bg = localMean(FloatArray(n) { if (alpha[it] < 0.05f) 1f else 0f })
        }

        // 4b. Colour-model cleanup near the outline. The coarse mask can spill over background objects beside the head
        //     and shoulders (door panels, frames, shelves). Learn which colours belong to the background and which to the
        //     person (from the person's interior, away from the edges), then whiten edge pixels whose colour is common in
        //     the background but rare on the person. Colours seen in neither (e.g. dark hair on a light wall) are kept.
        run {
            val edgeR = max(8, (w * 0.08f).roundToInt())
            val nearBg = boxSum(FloatArray(n) { if (ma[it] < 0.5f) 1f else 0f }, w, h, edgeR)
            fun bin(p: Int) = ((p shr 20 and 0xF) shl 8) or ((p shr 12 and 0xF) shl 4) or (p shr 4 and 0xF)
            val fgH = FloatArray(4096); val bgH = FloatArray(4096)
            for (i in 0 until n) {
                if (ma[i] > 0.95f && nearBg[i] <= 0f) fgH[bin(px[i])]++
                else if (ma[i] < 0.05f) bgH[bin(px[i])]++
            }
            // Spread each histogram to neighbouring colour bins so near-identical shades count too.
            fun smooth(hh: FloatArray): FloatArray {
                val out = FloatArray(4096)
                for (r in 0 until 16) for (g in 0 until 16) for (b in 0 until 16) {
                    var sum = 0f
                    for (dr in -1..1) for (dg in -1..1) for (db in -1..1) {
                        val rr = r + dr; val gg = g + dg; val bb = b + db
                        if (rr in 0..15 && gg in 0..15 && bb in 0..15) sum += hh[(rr shl 8) or (gg shl 4) or bb]
                    }
                    out[(r shl 8) or (g shl 4) or b] = sum
                }
                return out
            }
            val fgS = smooth(fgH); val bgS = smooth(bgH)
            val fgT = fgS.sum(); val bgT = bgS.sum()
            if (fgT > 0f && bgT > 0f) {
                val cap = FloatArray(n) { 1f }
                for (i in 0 until n) {
                    if (nearBg[i] <= 0f || alpha[i] <= 0f || inFace(i)) continue
                    val k = bin(px[i])
                    val pf = (fgS[k] + 1f) / (fgT + 4096f); val pb = (bgS[k] + 1f) / (bgT + 4096f)
                    val ratio = pf / (pf + pb)                       // 0 = clearly background colour, 1 = clearly person
                    cap[i] = ((ratio - 0.12f) / 0.23f).coerceIn(0f, 1f)
                }
                // Light spatial smoothing so the cleanup doesn't leave speckles.
                val sm = boxSum(cap, w, h, 2); val cnt = boxSum(FloatArray(n) { 1f }, w, h, 2)
                for (i in 0 until n) alpha[i] = min(alpha[i], sm[i] / cnt[i])
            }
        }

        // 5. Composite with colour decontamination: replace the background *behind* the hair
        //    with white rather than fading the hair itself:  out = I + (1-a)*(white - B).
        for (i in 0 until n) {
            val a = alpha[i]
            px[i] = when {
                a <= 0f -> AColor.WHITE
                a >= 1f -> px[i]
                else -> {
                    val k = 1f - a
                    AColor.rgb(
                        (r[i] + k * (255f - bR[i])).roundToInt().coerceIn(0, 255),
                        (g[i] + k * (255f - bG[i])).roundToInt().coerceIn(0, 255),
                        (b[i] + k * (255f - bB[i])).roundToInt().coerceIn(0, 255)
                    )
                }
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }
}

// The segmenter sometimes marks unrelated objects (lamps, posters) as "person".
// Keep only the largest connected region (plus a small margin for its soft edge); zero the rest.
fun keepLargestRegion(mask: FloatArray, mw: Int, mh: Int, thr: Float = 0.2f) {
    val n = mw * mh
    val label = IntArray(n); val queue = IntArray(n)
    var best = 0; var bestSize = 0; var next = 0
    for (s in 0 until n) {
        if (mask[s] < thr || label[s] != 0) continue
        next++; var head = 0; var tail = 0; queue[tail++] = s; label[s] = next
        while (head < tail) {
            val p = queue[head++]; val x = p % mw; val y = p / mw
            if (x > 0 && label[p - 1] == 0 && mask[p - 1] >= thr) { label[p - 1] = next; queue[tail++] = p - 1 }
            if (x < mw - 1 && label[p + 1] == 0 && mask[p + 1] >= thr) { label[p + 1] = next; queue[tail++] = p + 1 }
            if (y > 0 && label[p - mw] == 0 && mask[p - mw] >= thr) { label[p - mw] = next; queue[tail++] = p - mw }
            if (y < mh - 1 && label[p + mw] == 0 && mask[p + mw] >= thr) { label[p + mw] = next; queue[tail++] = p + mw }
        }
        if (tail > bestSize) { bestSize = tail; best = next }
    }
    if (best == 0) return
    val margin = max(2, mw / 100)
    val near = boxSum(FloatArray(n) { if (label[it] == best) 1f else 0f }, mw, mh, margin)
    for (i in 0 until n) if (label[i] != best && (label[i] != 0 || near[i] <= 0f)) mask[i] = 0f
}

// Separable box sum with radius rad (window clipped at the edges). O(n) regardless of radius.
fun boxSum(src: FloatArray, w: Int, h: Int, rad: Int): FloatArray {
    val tmp = FloatArray(w * h); val out = FloatArray(w * h)
    for (y in 0 until h) {
        val o = y * w; var s = 0f
        for (x in 0..min(rad, w - 1)) s += src[o + x]
        for (x in 0 until w) {
            tmp[o + x] = s
            val add = x + rad + 1; if (add < w) s += src[o + add]
            val sub = x - rad; if (sub >= 0) s -= src[o + sub]
        }
    }
    for (x in 0 until w) {
        var s = 0f
        for (y in 0..min(rad, h - 1)) s += tmp[y * w + x]
        for (y in 0 until h) {
            out[y * w + x] = s
            val add = y + rad + 1; if (add < h) s += tmp[add * w + x]
            val sub = y - rad; if (sub >= 0) s -= tmp[sub * w + x]
        }
    }
    return out
}
