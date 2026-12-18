package com.example.passportphoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Measures "Enhance photo" on real photos on the phone. Numbers only, in logcat (tag Enhance); writes no images.
 * Input: the app's crops in <app external files>/tests/out-app/<name>_before.jpg (saved by "Save photo" in debug builds).
 * Run:   ./gradlew :app:installDebug :app:installDebugAndroidTest
 *          adb shell am instrument -w -e class com.example.passportphoto.EnhanceDeviceTest \
 *            com.example.passportphoto.test/androidx.test.runner.AndroidJUnitRunner
 *          Not connectedDebugAndroidTest: it can uninstall the app afterwards, which deletes the photos in tests/.
 */
@RunWith(AndroidJUnit4::class)
class EnhanceDeviceTest {
    private fun lum(p: Int) = 0.2126f * android.graphics.Color.red(p) + 0.7152f * android.graphics.Color.green(p) + 0.0722f * android.graphics.Color.blue(p)
    private fun mean(b: Bitmap, r: Rect): Float {
        var s = 0f; var n = 0
        for (y in r.top until r.bottom step 2) for (x in r.left until r.right step 2) { s += lum(b.getPixel(x, y)); n++ }
        return s / maxOf(1, n)
    }
    private fun pct(v: Float) = "%.0f%%".format(v * 100)

    @Test
    fun measure() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(File(ctx.getExternalFilesDir(null), "tests"), "out-app")
        val files = dir.listFiles { f -> f.name.endsWith("_before.jpg") }?.sortedBy { it.name } ?: emptyList()
        Log.i(TAG, "photos=${files.size}  (side-light check: under 15% = pass, 15-30% = check, over 30% = fix)")
        var i = 0
        for (f in files) {
            i++
            val c = capSize(BitmapFactory.decodeFile(f.path) ?: continue)
            val face0 = largestFace(c, details = true)
            if (face0 == null) { Log.i(TAG, "#$i no face"); continue }
            val fr = face0.boundingBox
            val inner = Rect(fr.left + fr.width() / 4, fr.top + fr.height() * 3 / 10, fr.right - fr.width() / 4, fr.bottom - fr.height() / 5)
            val corner = Rect(0, 0, c.width / 10, c.height / 10)
            val side0 = cheekDiff(c, face0) ?: continue
            val skin0 = mean(c, inner); val bg0 = mean(c, corner)
            val px0 = IntArray(c.width * c.height).also { c.getPixels(it, 0, c.width, 0, 0, c.width, c.height) }
            val sb = StringBuilder("#$i ${c.width}px grain ${"%.1f".format(estimateNoise(px0, c.width, c.height))} side ${pct(side0)}")
            for (lv in EnhanceLevel.entries) {
                val t0 = System.nanoTime()
                val e = enhancePhoto(c, lv)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val side = largestFace(e.bitmap, details = true)?.let { cheekDiff(e.bitmap, it) }
                val skin = mean(e.bitmap, inner); val bg = mean(e.bitmap, corner)
                sb.append(" | ${lv.label}: side ${side?.let { pct(it) } ?: "?"}, skin ${"%+.0f%%".format((skin / skin0 - 1) * 100)}, " +
                    "bg ${"%+.0f".format(bg - bg0)}, lifted ${if (e.shadowsLifted) "y" else "n"}, ${ms}ms")
            }
            Log.i(TAG, sb.toString())
        }
    }

    companion object { const val TAG = "Enhance" }
}
