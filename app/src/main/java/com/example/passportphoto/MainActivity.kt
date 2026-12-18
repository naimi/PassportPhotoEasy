package com.example.passportphoto

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Paint
import android.graphics.RectF
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import androidx.compose.foundation.Image
import com.google.mlkit.vision.common.InputImage
import dagger.hilt.android.AndroidEntryPoint
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

enum class Status(val label: String, val color: Color) {
    PASS("Pass", Color(0xFF2E9E5B)), CHECK("Check", Color(0xFFD68A00)), FIX("Fix", Color(0xFFD9473F))
}
/** `section` is the guideline section (see Sections) that explains how to fix it. */
data class Check(val status: Status, val title: String, val detail: String = "", val section: String = "")

// ---- Image helpers: pixels are only modified by the optional white background and light correction ----

fun decode(ctx: Context, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        if (max(info.size.width, info.size.height) > 4096) dec.setTargetSampleSize(2)
    }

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

// `c` is the final photo (maybe with the white background); `orig` is the same crop before any background change.
// Lighting is judged on `orig`, so a replaced white background can't hide or fake a lighting problem.
// `cheekDiff` (from measureHead, skin-only) replaces the half-frame comparison for side lighting when available.
/** Start of the side-lighting check's title; the Review step looks for it when the light correction evened it out. */
const val SIDE_LIGHT = "One side of the face"

fun analyze(c: Bitmap, orig: Bitmap = c, cheekDiff: Float? = null): List<Check> {
    val out = mutableListOf<Check>()
    if (min(c.width, c.height) >= 600) out += Check(Status.PASS, "Resolution ${c.width} × ${c.height} px", "Needs at least 600 pixels on the short side.")
    else out += Check(Status.FIX, "Too small: ${c.width} × ${c.height} px", "Zoom out or retake. Upscaling isn’t allowed.")

    val n = 160
    val t = Bitmap.createScaledBitmap(c, n, n, true)
    val px = IntArray(n * n); t.getPixels(px, 0, n, 0, 0, n, n)
    val g = FloatArray(n * n) { 0.2126f * AColor.red(px[it]) + 0.7152f * AColor.green(px[it]) + 0.0722f * AColor.blue(px[it]) }

    // Background: a strip along the top and sides. Hair often reaches into it, so use the median and the spread of the
    // middle half (25th–75th percentile) instead of mean and standard deviation, which dark hair would drag down.
    val strip = ArrayList<Float>()
    for (y in 0 until n) for (x in 0 until n) if (y < n * 0.12 || x < n * 0.08 || x > n * 0.92) strip += g[y * n + x]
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
            else if (y < n * 0.12 || x < n * 0.08 || x > n * 0.92) bg += v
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

/** A digital file ready to save: the JPEG bytes and its pixel size. */
class DigitalFile(val bytes: ByteArray, val width: Int, val height: Int) { val kb get() = (bytes.size + 999) / 1000 }

/**
 * Scale the photo so its long side is exactly `ex.longSide` px, then encode it as JPEG at the highest quality
 * (95 down to 50) that fits under `ex.maxKb`. Aims 5% under the limit, since portals differ on whether a KB is
 * 1000 or 1024 bytes. Returns null if even the lowest quality is too big.
 */
fun encodeDigital(c: Bitmap, ex: DigitalExport): DigitalFile? {
    val k = ex.longSide.toFloat() / max(c.width, c.height)
    val w = (c.width * k).roundToInt(); val h = (c.height * k).roundToInt()
    val b = if (w == c.width && h == c.height) c else Bitmap.createScaledBitmap(c, w, h, true)
    val limit = ex.maxKb?.let { it * 1000 * 95 / 100 }
    var q = 95
    while (true) {
        val bytes = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
        if (limit == null || bytes.size <= limit) return DigitalFile(bytes, w, h)
        if (q <= 50) return null
        q -= 5
    }
}

fun savePhoto(ctx: Context, c: Bitmap, ex: DigitalExport): Pair<DigitalFile, Uri>? {
    val f = encodeDigital(c, ex) ?: return null
    val tag = ex.label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    return saveBytes(ctx, f.bytes, "passport-photo-$tag-${System.currentTimeMillis()}.jpg")?.let { f to it }
}

// Date the photo was taken, from its EXIF data (gallery photos), or null if it has none.
fun photoDate(ctx: Context, uri: Uri): Long? = try {
    ctx.contentResolver.openInputStream(uri)?.use { input ->
        val ex = android.media.ExifInterface(input)
        val t = ex.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: ex.getAttribute(android.media.ExifInterface.TAG_DATETIME) ?: return@use null
        java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).parse(t)?.time
    }
} catch (e: Exception) { null }

/**
 * Checks about the photo itself rather than the face: how recent it is, and (where the document asks) a coloured top
 * and visible shoulders. `orig` is the crop before any background change; `taken` is null if the date is unknown.
 */
fun photoChecks(spec: PhotoSpec, m: HeadMeasure?, orig: Bitmap, fromCamera: Boolean, taken: Long?): List<Check> {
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
        // Shirt area: bottom of the frame, either side of the neck's centre.
        val n = 120; val t = Bitmap.createScaledBitmap(orig, n, n, true)
        val lum = ArrayList<Float>(); val sat = ArrayList<Float>()
        for (y in (n * 0.88).toInt() until (n * 0.98).toInt()) for (x in (n * 0.20).toInt() until (n * 0.80).toInt()) {
            val p = t.getPixel(x, y); val r = AColor.red(p); val g = AColor.green(p); val b = AColor.blue(p)
            lum += 0.2126f * r + 0.7152f * g + 0.0722f * b
            sat += (maxOf(r, g, b) - minOf(r, g, b)).toFloat()
        }
        lum.sort(); sat.sort()
        val white = lum[lum.size / 2] > 190f && sat[sat.size / 2] < 25f
        out += if (white) Check(Status.FIX, "Top looks white", "Wear a coloured top so you stand out from the white background.", appearance)
        else Check(Status.PASS, "Coloured top", section = appearance)
    }
    if (spec.shoulders && m != null) {
        // The chin sits at ~70% of the height when framed in the oval; much lower and the shoulders are cut off.
        out += if (m.chin > 0.82f) Check(Status.FIX, "Shoulders not visible", "Pinch to zoom out so your shoulders are in the photo.", Sections.SIZE)
        else Check(Status.PASS, "Shoulders visible", section = Sections.SIZE)
    }
    return out
}

fun isDebugBuild(ctx: Context) = ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

// Debug builds only (see caller): writes the inputs and output of a save into the app's test folder,
// <external files>/tests/, so the batch test can re-run them. Same timestamp ties the three files together:
//   tests/app-<t>.jpg                     full original photo (batch test input)
//   tests/out-app/app-<t>_before.jpg      framed crop without background replacement
//   tests/out-app/app-<t>_after.jpg       what was saved to the gallery
fun saveTestCopies(ctx: Context, original: Bitmap, before: Bitmap, after: Bitmap) {
    try {
        val dir = File(ctx.getExternalFilesDir(null), "tests"); val out = File(dir, "out-app").apply { mkdirs() }
        val t = System.currentTimeMillis()
        fun put(b: Bitmap, f: File) = f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        put(original, File(dir, "app-$t.jpg"))
        put(before, File(out, "app-${t}_before.jpg"))
        put(after, File(out, "app-${t}_after.jpg"))
    } catch (e: Exception) { /* test copies are best-effort */ }
}

fun saveJpeg(ctx: Context, bmp: Bitmap, name: String): Uri? =
    saveBytes(ctx, java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray(), name)

/** Write ready-made JPEG bytes to Pictures/PassportPhoto. Returns the saved image, or null if it failed. */
fun saveBytes(ctx: Context, bytes: ByteArray, name: String): Uri? {
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PassportPhoto")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
    val ok = try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes); true } ?: false } catch (e: Exception) { false }
    if (!ok) ctx.contentResolver.delete(uri, null, null)
    return uri.takeIf { ok }
}

/** Open a saved image in the phone's gallery app. */
fun openImage(ctx: Context, uri: Uri) = try {
    ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
} catch (e: ActivityNotFoundException) {
    Toast.makeText(ctx, "No app found to open the photo", Toast.LENGTH_LONG).show()
}

/** Share a saved image through the system share sheet. */
fun shareImage(ctx: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share photo"))
}

// 4 × 6 in print sheet, landscape, at 300 DPI = 1800 × 1200 px. The 3:2 shape fills 4×6 paper exactly,
// so kiosks and photo labs print each photo at exactly 2 × 2 in.
// 2-up (default): photos sit ≥ 0.75 in from every edge so borderless-print cropping can't touch them.
// 4-up: a 2 × 2 grid fills the full 4 in height, so the top and bottom edges may lose ~1 mm to that cropping.
/** 4 × 6 in sheet for any size: 2 × 2 in keeps its 2-up/4-up layouts, other sizes get the most copies that fit. */
fun renderPrintSheet(c: Bitmap, spec: PhotoSpec, fourUp: Boolean = false): Bitmap =
    if (spec.widthMm == spec.heightMm) renderPrintSheet(c, fourUp) else renderGridSheet(c, spec)

/** How many copies of this size fit on a 4 × 6 in sheet (see renderGridSheet). */
fun copiesPerSheet(spec: PhotoSpec): Int {
    if (spec.widthMm == spec.heightMm) return 2
    val g = gridFor(spec); return g.first * g.second
}

// Columns and rows on a landscape 6 × 4 in sheet at 300 DPI, ≥ 0.15 in from the edges (borderless prints lose ~1 mm)
// and 0.1 in between photos for cutting.
private fun gridFor(spec: PhotoSpec): Pair<Int, Int> {
    val dpi = 300f; val pw = spec.widthMm / 25.4f * dpi; val ph = spec.heightMm / 25.4f * dpi
    val margin = 0.15f * dpi; val gap = 0.1f * dpi
    val cols = ((6 * dpi - 2 * margin + gap) / (pw + gap)).toInt().coerceAtLeast(1)
    val rows = ((4 * dpi - 2 * margin + gap) / (ph + gap)).toInt().coerceAtLeast(1)
    return cols to rows
}

fun renderGridSheet(c: Bitmap, spec: PhotoSpec): Bitmap {
    val dpi = 300f
    val sheet = Bitmap.createBitmap((6 * dpi).roundToInt(), (4 * dpi).roundToInt(), Bitmap.Config.ARGB_8888)
    val cv = Canvas(sheet); cv.drawColor(AColor.WHITE)
    val pw = spec.widthMm / 25.4f * dpi; val ph = spec.heightMm / 25.4f * dpi; val gap = 0.1f * dpi
    val (cols, rows) = gridFor(spec)
    val left = (sheet.width - (cols * pw + (cols - 1) * gap)) / 2; val top = (sheet.height - (rows * ph + (rows - 1) * gap)) / 2
    val img = Bitmap.createScaledBitmap(c, pw.roundToInt(), ph.roundToInt(), true)
    val mark = Paint().apply { color = AColor.LTGRAY; strokeWidth = 2f }
    for (r in 0 until rows) for (col in 0 until cols) {
        val x = left + col * (pw + gap); val y = top + r * (ph + gap)
        cv.drawBitmap(img, null, RectF(x, y, x + pw, y + ph), Paint(Paint.FILTER_BITMAP_FLAG))
        // Thin outline just outside each photo to cut along (the photos' own background is often white too).
        cv.drawRect(RectF(x - 2f, y - 2f, x + pw + 2f, y + ph + 2f), mark.apply { style = Paint.Style.STROKE })
    }
    return sheet
}

fun renderPrintSheet(c: Bitmap, fourUp: Boolean = false): Bitmap {
    val dpi = 300f
    val sheet = Bitmap.createBitmap((6 * dpi).roundToInt(), (4 * dpi).roundToInt(), Bitmap.Config.ARGB_8888)
    val cv = Canvas(sheet)
    cv.drawColor(AColor.WHITE)
    val photo = 2 * dpi; val gap = 0.5f * dpi
    val left = (sheet.width - 2 * photo - gap) / 2; val top = (sheet.height - photo) / 2
    val img = if (c.width != photo.roundToInt()) Bitmap.createScaledBitmap(c, photo.roundToInt(), photo.roundToInt(), true) else c
    val mark = Paint().apply { color = AColor.GRAY; strokeWidth = 2f }
    val inset = 0.06f * dpi; val len = 0.15f * dpi
    if (fourUp) {
        val guide = Paint().apply { color = AColor.LTGRAY; strokeWidth = 2f }
        for (col in 0..1) {
            val x0 = left + col * (photo + gap); val x1 = x0 + photo
            for (row in 0..1) cv.drawBitmap(img, null, RectF(x0, row * photo, x1, (row + 1) * photo), Paint(Paint.FILTER_BITMAP_FLAG))
            // Photos touch the top and bottom of the paper, so the side cut lines run full height just outside each column.
            cv.drawLine(x0 - 2f, 0f, x0 - 2f, sheet.height.toFloat(), guide)
            cv.drawLine(x1 + 2f, 0f, x1 + 2f, sheet.height.toFloat(), guide)
            // Ticks either side of the column mark where the two stacked photos meet.
            cv.drawLine(x0 - inset - len, photo, x0 - inset, photo, mark)
            cv.drawLine(x1 + inset, photo, x1 + inset + len, photo, mark)
        }
        return sheet
    }
    for (i in 0..1) {
        val r = RectF(left + i * (photo + gap), top, left + i * (photo + gap) + photo, top + photo)
        cv.drawBitmap(img, null, r, Paint(Paint.FILTER_BITMAP_FLAG))
        // Cut marks sit just outside each corner so they never print on the photo itself.
        for ((cx, sx) in listOf(r.left to -1, r.right to 1)) for ((cy, sy) in listOf(r.top to -1, r.bottom to 1)) {
            cv.drawLine(cx + sx * inset, cy, cx + sx * (inset + len), cy, mark)
            cv.drawLine(cx, cy + sy * inset, cx, cy + sy * (inset + len), mark)
        }
    }
    val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.GRAY; textSize = 0.1f * dpi; textAlign = Paint.Align.CENTER }
    cv.drawText("Each photo is 2 × 2 in. Order or print as a 4 × 6 in photo, then cut along the marks.", sheet.width / 2f, sheet.height - 0.4f * dpi, txt)
    return sheet
}
