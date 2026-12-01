package com.example.passportphoto

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.Context
import android.graphics.Bitmap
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
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.isSystemInDarkTheme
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
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }
}

enum class Status(val label: String, val color: Color) {
    PASS("Pass", Color(0xFF2E9E5B)), CHECK("Check", Color(0xFFD68A00)), FIX("Fix", Color(0xFFD9473F))
}
data class Check(val status: Status, val title: String, val detail: String = "")

// ---- Image helpers: crop and measure only; pixels are never modified ----

fun decode(ctx: Context, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        if (max(info.size.width, info.size.height) > 4096) dec.setTargetSampleSize(2)
    }

fun clampOff(o: Offset, s: Float, b: Bitmap, frame: Float) = Offset(
    o.x.coerceIn(frame - b.width * s, 0f), o.y.coerceIn(frame - b.height * s, 0f)
)

fun cropSquare(b: Bitmap, off: Offset, s: Float, frame: Float): Bitmap {
    val side = (frame / s).roundToInt().coerceIn(1, min(b.width, b.height))
    val x = (-off.x / s).roundToInt().coerceIn(0, b.width - side)
    val y = (-off.y / s).roundToInt().coerceIn(0, b.height - side)
    return Bitmap.createBitmap(b, x, y, side, side)
}

fun analyze(c: Bitmap): List<Check> {
    val out = mutableListOf<Check>()
    if (c.width >= 600) out += Check(Status.PASS, "Resolution ${min(c.width, 1200)} × ${min(c.width, 1200)} px", "Needs 600 to 1200 pixels square.")
    else out += Check(Status.FIX, "Too small: ${c.width} px across", "Zoom out or retake. Upscaling isn’t allowed.")

    val n = 160
    val t = Bitmap.createScaledBitmap(c, n, n, true)
    val px = IntArray(n * n); t.getPixels(px, 0, n, 0, 0, n, n)
    val g = FloatArray(n * n) { 0.2126f * AColor.red(px[it]) + 0.7152f * AColor.green(px[it]) + 0.0722f * AColor.blue(px[it]) }

    var sum = 0f; var sq = 0f; var cnt = 0
    for (y in 0 until n) for (x in 0 until n) if (y < n * 0.12 || x < n * 0.08 || x > n * 0.92) {
        val l = g[y * n + x]; sum += l; sq += l * l; cnt++
    }
    val mean = sum / cnt; val sd = sqrt(max(0f, sq / cnt - mean * mean))
    out += when {
        mean >= 205 && sd < 25 -> Check(Status.PASS, "Background looks white and even")
        mean >= 185 -> Check(Status.CHECK, "Background may be grey or uneven", "Move away from the wall and add soft front light. Retake, don’t edit.")
        else -> Check(Status.FIX, "Background is too dark or busy", "Stand in front of a plain white or off-white wall.")
    }

    var l = 0f; var r = 0f; var k = 0
    for (y in (n * 0.25).toInt() until (n * 0.7).toInt()) {
        for (x in (n * 0.3).toInt() until (n * 0.5).toInt()) l += g[y * n + x]
        for (x in (n * 0.5).toInt() until (n * 0.7).toInt()) r += g[y * n + x]
        k += (n * 0.2).toInt()
    }
    val diff = abs(l - r) / k / max(1f, (l + r) / (2f * k))
    out += when {
        diff < 0.15f -> Check(Status.PASS, "Lighting looks even across the face")
        diff < 0.3f -> Check(Status.CHECK, "One side of the face is brighter", "Face a window or lamp so both sides get equal light.")
        else -> Check(Status.FIX, "One side of the face is much brighter", "Face a window or lamp so both sides get equal light.")
    }

    var lm = 0f; var lc = 0; val lap = ArrayList<Float>()
    for (y in (n * 0.2).toInt() until (n * 0.8).toInt()) for (x in (n * 0.2).toInt() until (n * 0.8).toInt()) {
        val p = y * n + x; val v = 4 * g[p] - g[p - 1] - g[p + 1] - g[p - n] - g[p + n]
        lap += v; lm += v; lc++
    }
    lm /= lc; var lv = 0f; for (v in lap) lv += (v - lm) * (v - lm); lv /= lc
    out += if (lv >= 25f) Check(Status.PASS, "Photo looks sharp")
    else Check(Status.CHECK, "Photo may be blurry", "Hold the phone steady and clean the lens.")
    return out
}

// Optional: keeps the person, fills everything else with white. Only runs if the user turns it on.
suspend fun placeOnWhite(src: Bitmap): Bitmap {
    val seg = Segmentation.getClient(
        SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build()
    )
    try {
        val m = suspendCancellableCoroutine { cont ->
            seg.process(InputImage.fromBitmap(src, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        val w = src.width; val h = src.height; val mw = m.width; val mh = m.height; val n = w * h
        val buf = m.buffer; buf.rewind()
        val mask = FloatArray(mw * mh) { buf.float }
        keepLargestRegion(mask, mw, mh)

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
        val unknown = BooleanArray(n) { ma[it] < 0.9f && (ma[it] > 0.05f || near[it] > 0f) }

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
        val fg = localMean(FloatArray(n) { if (ma[it] > 0.9f) 1f else 0f })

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
                // Kill faint noise in the wall, keep real strands.
                var cleaned = ((ca - 0.1f) / 0.9f).coerceIn(0f, 1f) * fit
                // Outside the model's mask, fade out smoothly towards the outer edge of the ring
                // instead of stopping at a hard boundary.
                if (ma[i] <= 0.05f) cleaned *= (near[i] / ringArea / 0.3f).coerceIn(0f, 1f)
                val hw = hairW[i / w]
                alpha[i] = hw * (conf * cleaned + (1f - conf) * base) + (1f - hw) * base
            }
            // Second pass: re-estimate background excluding pixels now known to be hair.
            if (pass == 0) bg = localMean(FloatArray(n) { if (alpha[it] < 0.05f) 1f else 0f })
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
    } finally { seg.close() }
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

// Final output: square crop, capped at 1200 px, optionally on white. Second value is false if white replacement failed.
suspend fun finalCrop(b: Bitmap, off: Offset, s: Float, frame: Float, whiten: Boolean): Pair<Bitmap, Boolean> {
    var c = cropSquare(b, off, s, frame)
    if (c.width > 1200) c = Bitmap.createScaledBitmap(c, 1200, 1200, true)
    if (!whiten) return c to true
    return try { placeOnWhite(c) to true } catch (e: Exception) { c to false }
}

fun savePhoto(ctx: Context, c: Bitmap): Boolean {
    val bmp = if (c.width > 1200) Bitmap.createScaledBitmap(c, 1200, 1200, true) else c
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "passport-photo-${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PassportPhoto")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
    return ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } ?: false
}

@Composable
fun Screen() {
    val ctx = LocalContext.current
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var off by remember { mutableStateOf(Offset.Zero) }
    var frame by remember { mutableFloatStateOf(0f) }
    var checks by remember { mutableStateOf(listOf<Check>()) }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    var whiten by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Bitmap?>(null) }
    var segFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var showCam by remember { mutableStateOf(false) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showCam = true else Toast.makeText(ctx, "Camera permission is needed to take a photo.", Toast.LENGTH_LONG).show()
    }

    fun load(uri: Uri) {
        try {
            val b = decode(ctx, uri)
            val s = frame / min(b.width, b.height)
            bmp = b; zoom = 1f
            off = clampOff(Offset((frame - b.width * s) / 2, (frame - b.height * s) / 2), s, b, frame)
        } catch (e: Exception) {
            Toast.makeText(ctx, "That photo couldn’t be opened. Choose a JPEG or PNG.", Toast.LENGTH_LONG).show()
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) load(u) }
    val cam = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) camUri?.let { load(it) } }

    val b = bmp
    val s = if (b != null && frame > 0) frame / min(b.width, b.height) * zoom else 1f

    LaunchedEffect(b, zoom, off, frame, whiten) {
        if (b != null && frame > 0) {
            delay(300)
            busy = true
            val (c, ok) = withContext(Dispatchers.Default) { finalCrop(b, off, s, frame, whiten) }
            segFailed = !ok; result = c
            checks = withContext(Dispatchers.Default) { analyze(c) }
            busy = false
        }
    }

    if (showCam) {
        CameraScreen(onPhoto = { u -> showCam = false; load(u) }, onClose = { showCam = false })
        return
    }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Passport photo checker", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Crops to the square US format and checks your photo. It never edits it: the State Department rejects photos changed with software, filters, or AI. Retake instead of fixing.",
            style = MaterialTheme.typography.bodyMedium
        )
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .onSizeChanged { frame = it.width.toFloat() }
                .border(2.dp, MaterialTheme.colorScheme.primary).clipToBounds()
                .pointerInput(bmp) {
                    detectTransformGestures { c, pan, z, _ ->
                        val img = bmp ?: return@detectTransformGestures
                        val base = frame / min(img.width, img.height)
                        val nz = (zoom * z).coerceIn(1f, 4f); val r = nz / zoom
                        val moved = Offset(c.x - (c.x - off.x) * r, c.y - (c.y - off.y) * r) + pan
                        zoom = nz; off = clampOff(moved, base * nz, img, frame)
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (b == null) Text("Take or choose a photo.\nUse a plain white wall and even light.", Modifier.padding(24.dp))
            else {
                val ib = remember(b) { b.asImageBitmap() }
                Canvas(Modifier.fillMaxSize()) {
                    drawImage(ib, dstOffset = IntOffset(off.x.roundToInt(), off.y.roundToInt()),
                        dstSize = IntSize((b.width * s).roundToInt(), (b.height * s).roundToInt()))
                    val w = size.width; val gold = Color(0xFFFFC53D)
                    drawOval(gold, Offset(w * 0.28f, w * 0.15f), Size(w * 0.44f, w * 0.62f),
                        style = Stroke(3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(24f, 16f))))
                    drawLine(gold, Offset(w * 0.36f, w * 0.15f), Offset(w * 0.64f, w * 0.15f), 4.dp.toPx())
                    drawLine(gold, Offset(w * 0.36f, w * 0.77f), Offset(w * 0.64f, w * 0.77f), 4.dp.toPx())
                }
            }
        }
        Text("Drag to move, pinch to zoom. Keep your head inside the oval.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) showCam = true
                else perm.launch(Manifest.permission.CAMERA)
            }) { Text("Take photo") }
            OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Choose photo") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Switch(checked = whiten, onCheckedChange = { whiten = it })
            Column {
                Text("Replace background with white (optional)")
                Text(
                    "Off by default. The State Department rejects altered photos and hasn’t clearly said whether background replacement is allowed. A real white wall is the safest choice.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        if (segFailed) Text("Background replacement failed, so your original background is kept.", color = Status.FIX.color)
        if (whiten && result != null && !segFailed) {
            Text("Result preview", style = MaterialTheme.typography.titleMedium)
            Image(result!!.asImageBitmap(), "Photo with white background", Modifier.size(160.dp).border(1.dp, MaterialTheme.colorScheme.outline))
        }
        if (checks.isNotEmpty()) {
            Text("Automatic checks (estimates)", style = MaterialTheme.typography.titleMedium)
            checks.forEach { c ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(c.status.label, color = c.status.color, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(52.dp))
                    Column {
                        Text(c.title)
                        if (c.detail.isNotEmpty()) Text(c.detail, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Text("Check these yourself", style = MaterialTheme.typography.titleMedium)
        Text("• Head fills about 50% to 69% of the height\n• Both eyes open, neutral expression, mouth closed\n• Facing the camera, head not tilted\n• No glasses, hat, or filters\n• Taken within the last 6 months\n• No shadows on face or wall", style = MaterialTheme.typography.bodyMedium)
        Button(enabled = b != null && !busy, onClick = {
            if (b != null) scope.launch {
                val (c, ok) = withContext(Dispatchers.Default) { finalCrop(b, off, s, frame, whiten) }
                val saved = ok && withContext(Dispatchers.IO) { savePhoto(ctx, c) }
                val msg = when {
                    !ok -> "Background replacement failed. Nothing was saved."
                    saved -> "Saved to Pictures/PassportPhoto"
                    else -> "Couldn’t save the photo"
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
        }) { Text(if (busy) "Working…" else "Save JPEG") }
    }
}
