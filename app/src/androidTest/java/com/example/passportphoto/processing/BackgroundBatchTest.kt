package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.passportphoto.data.encodeDigital
import com.example.passportphoto.model.DigitalExport
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.STANDARD_35X45
import com.example.passportphoto.model.STANDARD_50X70
import com.example.passportphoto.model.US_PASSPORT
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Batch check for the white-background step. Not a pass/fail test: it writes images for a person to look at.
 *
 * Folder: <app external files>/tests/  (= /sdcard/Android/data/com.example.passportphoto/files/tests/)
 * Input:  the app's own crops, tests/out-app/<name>_before.jpg (saved by "Save photo" in debug builds), or else
 *         raw photos in tests/ framed like the app would.
 * Output: tests/out/<name>_{selfie,subject_plain}.jpg and <name>_compare.jpg
 *         (before | selfie+cleanup | subject plain), plus timings in logcat (tag BgBatch).
 *
 * Run:    ./gradlew :app:installDebug :app:installDebugAndroidTest
 *          adb shell am instrument -w -e class com.example.passportphoto.processing.BackgroundBatchTest \
 *            com.example.passportphoto.test/androidx.test.runner.AndroidJUnitRunner
 *          Not connectedDebugAndroidTest: it can uninstall the app afterwards, which deletes the photos in tests/.
 */
@RunWith(AndroidJUnit4::class)
class BackgroundBatchTest {
    @Test
    fun runAll() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(ctx.getExternalFilesDir(null), "tests")
        val out = File(dir, "out").apply { mkdirs() }
        // Prefer the exact crops saved by the app (tests/out-app/*_before.jpg); otherwise frame the raw photos.
        val crops = File(dir, "out-app").listFiles { f -> f.name.endsWith("_before.jpg") }?.sortedBy { it.name }
        val inputs: List<Pair<String, Bitmap>> =
            if (!crops.isNullOrEmpty()) crops.mapNotNull { f -> BitmapFactory.decodeFile(f.path)?.let { f.name.removeSuffix("_before.jpg") to it } }
            else (dir.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") } ?: emptyArray())
                .sortedBy { it.name }.mapNotNull { f -> decodeScaled(f)?.let { f.nameWithoutExtension to frameLikeApp(it) } }
        Log.i(TAG, "Running ${inputs.size} photos")
        // Print sheets for the non-square sizes, from a centre crop of the first photo in each shape.
        inputs.firstOrNull()?.let { (_, sq) ->
            for (sp in listOf(STANDARD_35X45, STANDARD_50X70)) {
                val cw = (sq.height * sp.aspect).toInt()
                val c = Bitmap.createBitmap(sq, (sq.width - cw) / 2, 0, cw, sq.height)
                save(renderPrintSheet(c, sp), File(out, "sheet_${sp.name.replace(" ", "")}.jpg"))
                Log.i(TAG, "${sp.name}: ${copiesPerSheet(sp)} per sheet")
            }
        }

        // label, outline model, run the extra cleanup steps?
        val variants = listOf(
            Triple("selfie", SegEngine.SELFIE, true),
            Triple("subject_plain", SegEngine.SUBJECT, false),
        )
        // Warm-up: the first subject-segmentation call is slow (model init) and may still be downloading.
        inputs.firstOrNull()?.let { (_, b) -> Log.i(TAG, "subject model ready: ${subjectMask(b) != null}") }

        for ((name, crop) in inputs) {
            val m = measureHead(crop)
            Log.i(TAG, "$name photo checks (India): chin=${m?.chin} " +
                photoChecks(INDIA_PASSPORT_ABROAD, m, crop, true, null).joinToString(" | ") { "${it.status}: ${it.title}" })
            Log.i(TAG, "$name pose: eyes=${m?.eyesOpen} smile=${m?.smiling} roll=${m?.roll} yaw=${m?.yaw} pitch=${m?.pitch} -> " +
                poseChecks(m, INDIA_PASSPORT_ABROAD).joinToString(" | ") { "${it.status}: ${it.title}" })
            Log.i(TAG, "$name lighting (cheekDiff ${m?.cheekDiff}): " +
                analyze(crop, crop, m?.cheekDiff).drop(1).joinToString(" | ") { "${it.status}: ${it.title}" })
            for (ex in listOf(DigitalExport("240 KB", "", 600, 240), DigitalExport("200 KB", "", 600, 200))) {
                val f = encodeDigital(crop, ex)
                Log.i(TAG, "$name digital ${ex.label}: " + (f?.let { "${it.width}x${it.height} ${it.kb} KB (limit ${ex.maxKb})" } ?: "TOO BIG"))
            }
            val results = mutableListOf(crop)
            for ((label, engine, refine) in variants) {
                val t0 = System.currentTimeMillis()
                val r = try { placeOnWhite(crop, engine, refine) } catch (e: NoFaceException) { Log.i(TAG, "$name/$label: no face"); null }
                        catch (e: Exception) { Log.e(TAG, "$name/$label failed", e); null }
                Log.i(TAG, "$name/$label: ${System.currentTimeMillis() - t0} ms")
                if (r != null) save(r, File(out, "${name}_$label.jpg"))
                if (r != null && label == "subject_plain") Log.i(TAG, "$name white-bg background check: " + analyze(r, crop)[1].title)
                results += r ?: blank(crop)
            }
            // before | selfie | subject | subject_plain
            save(row(results), File(out, "${name}_compare.jpg"))
        }
    }

    private fun blank(like: Bitmap) = Bitmap.createBitmap(like.width, like.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }

    private fun row(list: List<Bitmap>): Bitmap {
        val size = 600; val gap = 12
        val out = Bitmap.createBitmap(list.size * size + (list.size - 1) * gap, size, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.rgb(255, 0, 255))   // magenta gaps, so white edges are visible
            list.forEachIndexed { i, b ->
                drawBitmap(b, null, Rect(i * (size + gap), 0, i * (size + gap) + size, size), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        return out
    }

    // Decode with the long side capped near 2400 px, like the app's decoder does for large photos.
    private fun decodeScaled(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / sample > 2400) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    // Square crop framed the way the app's oval asks for: face box ≈ 42% of the side, chin at ~70% down.
    // Falls back to a centre square if no face is found. Output capped at 1200 px like finalCrop().
    private suspend fun frameLikeApp(b: Bitmap): Bitmap {
        val face = largestFace(b)?.boundingBox
        val maxSide = min(b.width, b.height)
        val rect = if (face == null) {
            Rect((b.width - maxSide) / 2, (b.height - maxSide) / 2, (b.width + maxSide) / 2, (b.height + maxSide) / 2)
        } else {
            val side = (face.height() / 0.42f).roundToInt().coerceAtMost(maxSide)
            val left = (face.centerX() - side / 2).coerceIn(0, b.width - side)
            val top = (face.bottom - (side * 0.70f).roundToInt()).coerceIn(0, b.height - side)
            Rect(left, top, left + side, top + side)
        }
        var c = Bitmap.createBitmap(b, rect.left, rect.top, rect.width(), rect.height())
        if (c.width > 1200) c = Bitmap.createScaledBitmap(c, 1200, 1200, true)
        return c
    }

    private fun save(b: Bitmap, f: File) = f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }

    companion object { const val TAG = "BgBatch" }
}
