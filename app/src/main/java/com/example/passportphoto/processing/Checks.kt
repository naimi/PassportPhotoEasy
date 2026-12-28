package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Color as AColor
import androidx.compose.ui.graphics.Color
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.Sections
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

// The automatic checks on the cropped photo. Head size, position and pose are checked in HeadChecks.kt.

enum class Status(val label: String, val color: Color) {
    PASS("Pass", Color(0xFF2E9E5B)), CHECK("Check", Color(0xFFD68A00)), FIX("Fix", Color(0xFFD9473F))
}
/** `section` is the guideline section (see Sections) that explains how to fix it. */
data class Check(val status: Status, val title: String, val detail: String = "", val section: String = "")

/** Start of the side-lighting check's title; the Review step looks for it when the light correction evened it out. */
const val SIDE_LIGHT = "One side of the face"

// `c` is the final photo (maybe with the white background); `orig` is the same crop before any background change.
// Lighting is judged on `orig`, so a replaced white background can't hide or fake a lighting problem.
// `cheekDiff` (from measureHead, skin-only) replaces the half-frame comparison for side lighting when available.
// `closeUp`: the head fills the photo (see PhotoSpec.closeUp), so the background only shows in the upper corners.
fun analyze(c: Bitmap, orig: Bitmap = c, cheekDiff: Float? = null, closeUp: Boolean = false): List<Check> {
    val out = mutableListOf<Check>()
    if (min(c.width, c.height) >= 600) out += Check(Status.PASS, "Resolution ${c.width} × ${c.height} px", "Needs at least 600 pixels on the short side.")
    else out += Check(Status.FIX, "Too small: ${c.width} × ${c.height} px", "Zoom out or retake. Upscaling isn’t allowed.")

    val n = 160
    val t = Bitmap.createScaledBitmap(c, n, n, true)
    val px = IntArray(n * n); t.getPixels(px, 0, n, 0, 0, n, n)
    val g = FloatArray(n * n) { 0.2126f * AColor.red(px[it]) + 0.7152f * AColor.green(px[it]) + 0.0722f * AColor.blue(px[it]) }

    // Background: a strip along the top and sides. Hair often reaches into it, so use the median and the spread of the
    // middle half (25th–75th percentile) instead of mean and standard deviation, which dark hair would drag down.
    // In a close-up the sides are mostly hair, so only the two upper corners are used.
    fun isBackground(x: Int, y: Int) =
        if (closeUp) min(x, n - 1 - x) + y < n * 0.24 else y < n * 0.12 || x < n * 0.08 || x > n * 0.92
    val strip = ArrayList<Float>()
    for (y in 0 until n) for (x in 0 until n) if (isBackground(x, y)) strip += g[y * n + x]
    strip.sort()
    fun pct(p: Float) = strip[((strip.size - 1) * p).toInt()]
    val median = pct(0.5f); val spread = pct(0.75f) - pct(0.25f)
    out += when {
        median >= 205 && spread < 20 -> Check(Status.PASS, "Background looks white and even")
        median >= 185 -> Check(Status.CHECK, "Background may be grey or uneven", "Move away from the wall and add soft front light. Retake, don’t edit.")
        else -> Check(Status.FIX, "Background is too dark or busy", "Stand in front of a plain white or off-white wall.")
    }

    val go = if (orig === c) g else {
        val to = Bitmap.createScaledBitmap(orig, n, n, true)
        val po = IntArray(n * n); to.getPixels(po, 0, n, 0, 0, n, n)
        FloatArray(n * n) { 0.2126f * AColor.red(po[it]) + 0.7152f * AColor.green(po[it]) + 0.0722f * AColor.blue(po[it]) }
    }

    var l = 0f; var r = 0f; var k = 0
    for (y in (n * 0.25).toInt() until (n * 0.7).toInt()) {
        for (x in (n * 0.3).toInt() until (n * 0.5).toInt()) l += go[y * n + x]
        for (x in (n * 0.5).toInt() until (n * 0.7).toInt()) r += go[y * n + x]
        k += (n * 0.2).toInt()
    }
    // Side lighting. Prefer the cheek comparison: on the 13 test photos the 6 side-lit ones measured 0.45–0.59 and
    // the even ones 0.01–0.10, and it ignores hair. The half-frame fallback is used when no face was found.
    val diff = cheekDiff ?: (abs(l - r) / k / max(1f, (l + r) / (2f * k)))
    out += when {
        diff < 0.15f -> Check(Status.PASS, "Lighting looks even across the face")
        diff < 0.3f -> Check(Status.CHECK, "$SIDE_LIGHT is brighter", "Face a window or lamp so both sides get equal light.")
        else -> Check(Status.FIX, "$SIDE_LIGHT is much brighter", "Face a window or lamp so both sides get equal light.")
    }

    // Backlit: a window or lamp behind the person leaves the face dim and flat against a bright background.
    // Calibrated on 13 test photos: the two backlit ones had face spread 9–12 and a highlight gap of 90–98;
    // every other photo had spread ≥ 20 and gap ≤ 81.
    run {
        val face = ArrayList<Float>(); val bg = ArrayList<Float>()
        for (y in 0 until n) for (x in 0 until n) {
            val v = go[y * n + x]
            if (y >= n * 0.30 && y < n * 0.60 && x >= n * 0.38 && x < n * 0.62) face += v
            else if (isBackground(x, y)) bg += v
        }
        face.sort(); bg.sort()
        val fMean = face.average().toFloat()
        val fSd = sqrt(face.fold(0f) { a, v -> a + (v - fMean) * (v - fMean) } / face.size)
        val gap = bg[(bg.size - 1) * 9 / 10] - face[(face.size - 1) * 9 / 10]   // brightest background vs brightest face
        out += if (fSd < 16f && gap > 85f)
            Check(Status.FIX, "Light is behind you", "Your face is in shadow. Face the window or a lamp instead of having it behind you.")
        else Check(Status.PASS, "Face is well lit, not backlit")
    }

    var lm = 0f; var lc = 0; val lap = ArrayList<Float>()
    for (y in (n * 0.2).toInt() until (n * 0.8).toInt()) for (x in (n * 0.2).toInt() until (n * 0.8).toInt()) {
        val p = y * n + x; val v = 4 * g[p] - g[p - 1] - g[p + 1] - g[p - n] - g[p + n]
        lap += v; lm += v; lc++
    }
    lm /= lc; var lv = 0f; for (v in lap) lv += (v - lm) * (v - lm); lv /= lc
    out += if (lv >= 25f) Check(Status.PASS, "Photo looks sharp")
    else Check(Status.CHECK, "Photo may be blurry", "Hold the phone steady and clean the lens.")
    // First check is resolution (size); background, lighting and sharpness are all about the setup.
    return out.mapIndexed { i, c -> c.copy(section = if (i == 0) Sections.SIZE else Sections.SETUP) }
}

/**
 * Checks about the photo itself rather than the face: how recent it is, and (where the document asks) a coloured top
 * and visible shoulders. `orig` is the crop before any background change; `taken` is null if the date is unknown.
 * `whole` and `wholeHead` are the photo before cropping: a tight crop shows too little of the top to judge its colour.
 */
fun photoChecks(
    spec: PhotoSpec, m: HeadMeasure?, orig: Bitmap, fromCamera: Boolean, taken: Long?,
    whole: Bitmap = orig, wholeHead: HeadMeasure? = m,
): List<Check> {
    val out = mutableListOf<Check>()
    val appearance = Sections.APPEARANCE
    when {
        fromCamera -> out += Check(Status.PASS, "Taken today", section = appearance)
        taken != null -> {
            val days = (System.currentTimeMillis() - taken) / 86_400_000L
            out += if (days > 183) Check(Status.FIX, "Photo is about ${days / 30} months old", "It must be taken in the last 6 months. Take a new one.", appearance)
            else Check(Status.PASS, "Taken in the last 6 months", section = appearance)
        }
    }
    if (spec.colouredTop) {
        val area = wholeHead?.let { shirtArea(whole, it) }
        val lum = ArrayList<Float>(); val sat = ArrayList<Float>()
        if (area != null) for (i in 0 until 60) for (j in 0 until 12) {
            val p = whole.getPixel(area.left + area.width() * i / 60, area.top + area.height() * j / 12); val r = AColor.red(p); val g = AColor.green(p); val b = AColor.blue(p)
            lum += 0.2126f * r + 0.7152f * g + 0.0722f * b
            sat += (maxOf(r, g, b) - minOf(r, g, b)).toFloat()
        }
        lum.sort(); sat.sort()
        val white = area != null && lum[lum.size / 2] > 190f && sat[sat.size / 2] < 25f
        out += if (area == null) Check(Status.CHECK, "Can’t see your top", "Make sure it’s coloured, not white, so you stand out from the background.", appearance)
        else if (white) Check(Status.FIX, "Top looks white", "Wear a coloured top so you stand out from the white background.", appearance)
        else Check(Status.PASS, "Coloured top", section = appearance)
    }
    if (spec.shoulders && m != null) {
        // Framed in the oval, the chin sits at spec.chin; with much less room than that below it, the shoulders are cut off.
        out += if (1f - m.chin < (1f - spec.chin) * 0.6f) Check(Status.FIX, "Shoulders not visible", "Pinch to zoom out so your shoulders are in the photo.", Sections.SIZE)
        else Check(Status.PASS, "Shoulders visible", section = Sections.SIZE)
    }
    return out
}

/**
 * Where the top is in a photo: a band a third to half a head below the chin, one head wide. Null if less than half of the
 * band is in the photo.
 */
private fun shirtArea(b: Bitmap, m: HeadMeasure): Rect? {
    val head = m.head * b.height; val chin = m.chin * b.height; val cx = m.centerX * b.width
    val top = (chin + 0.30f * head).toInt(); val bottom = (chin + 0.47f * head).toInt()
    val shown = Rect((cx - head / 2).toInt().coerceAtLeast(0), top, (cx + head / 2).toInt().coerceAtMost(b.width), bottom.coerceAtMost(b.height))
    return shown.takeIf { it.width() > 0 && it.height() > 0 && it.height() >= (bottom - top) / 2 }
}
