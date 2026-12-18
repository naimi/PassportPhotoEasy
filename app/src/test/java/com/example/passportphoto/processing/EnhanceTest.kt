package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.example.passportphoto.model.Look
import com.example.passportphoto.model.US_PASSPORT
import com.example.passportphoto.ui.drawExamplePerson
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The light correction on the drawn example person. "Shadow on the face" darkens the right half of the face, like side
 * lighting. Writes before/after images to app/build/drawing-preview/enhance-*.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class EnhanceTest {
    private val n = 600
    // Face box of the drawing in the 2 × 2 in layout: x 0.332–0.668, y 0.17–0.70 (see drawExamplePerson).
    private val face = Rect((0.332f * n).toInt(), (0.17f * n).toInt(), (0.668f * n).toInt(), (0.70f * n).toInt())

    private fun person(look: Look): Bitmap {
        val img = ImageBitmap(n, n)
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, Canvas(img), Size(n.toFloat(), n.toFloat())) { drawExamplePerson(US_PASSPORT, look) }
        return img.asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun mean(b: Bitmap, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var s = 0f; var k = 0
        for (y in (y0 * n).toInt() until (y1 * n).toInt()) for (x in (x0 * n).toInt() until (x1 * n).toInt()) {
            val p = b.getPixel(x, y); s += 0.2126f * AColor.red(p) + 0.7152f * AColor.green(p) + 0.0722f * AColor.blue(p); k++
        }
        return s / k
    }
    // Cheeks, well inside the face, either side of the nose.
    private fun cheekRatio(b: Bitmap) = mean(b, 0.56f, 0.62f, 0.44f, 0.52f) / mean(b, 0.38f, 0.44f, 0.44f, 0.52f)

    private fun save(b: Bitmap, name: String) {
        val dir = File("build/drawing-preview").apply { mkdirs() }
        File(dir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun evensOutSideLightingAndLeavesHairAndBackgroundAlone() {
        val before = person(Look(shadow = true))
        save(before, "enhance-before.png")
        val ratio0 = cheekRatio(before)
        var last = ratio0
        for (lv in EnhanceLevel.entries) {
            val e = enhancePixels(before, lv, face)
            save(e.bitmap, "enhance-${lv.name.lowercase()}.png")
            val ratio = cheekRatio(e.bitmap)
            println("${lv.label}: shadowed/lit cheek ${"%.2f".format(ratio0)} -> ${"%.2f".format(ratio)}, lifted=${e.shadowsLifted}")
            assertTrue("each level evens out more", ratio > last - 0.005f); last = ratio
            assertTrue(e.shadowsLifted)
            // Hair above the face (dark) and the white background must not change much.
            val hair0 = mean(before, 0.45f, 0.55f, 0.12f, 0.15f); val hair = mean(e.bitmap, 0.45f, 0.55f, 0.12f, 0.15f)
            assertTrue("hair stays dark: $hair0 -> $hair", hair < hair0 * 1.25f + 3f)
            assertEquals(255f, mean(e.bitmap, 0.02f, 0.12f, 0.02f, 0.12f), 3f)
        }
        assertTrue("strong clearly evens the face: $ratio0 -> $last", last > ratio0 + 0.08f)
    }

    @Test
    fun evenlyLitFaceIsBarelyTouched() {
        val before = person(Look())
        val e = enhancePixels(before, EnhanceLevel.STRONG, face)
        assertFalse(e.shadowsLifted)
        val lit0 = mean(before, 0.40f, 0.60f, 0.40f, 0.55f); val lit = mean(e.bitmap, 0.40f, 0.60f, 0.40f, 0.55f)
        // Skin tone kept: the face's average brightness barely moves, in either direction.
        assertEquals("face brightness kept: $lit0 -> $lit", lit0, lit, lit0 * 0.04f)
    }

    // ---- Grain and sharpening ----

    private fun pixels(b: Bitmap) = IntArray(n * n).also { b.getPixels(it, 0, n, 0, 0, n, n) }
    private fun lumOf(p: Int) = 0.2126f * AColor.red(p) + 0.7152f * AColor.green(p) + 0.0722f * AColor.blue(p)
    /** Root-mean-square brightness difference inside the face. */
    private fun faceRms(x: IntArray, y: IntArray): Float {
        var s = 0.0; var k = 0
        for (yy in face.top until face.bottom) for (xx in face.left until face.right) {
            val d = lumOf(x[yy * n + xx]) - lumOf(y[yy * n + xx]); s += d * d; k++
        }
        return kotlin.math.sqrt(s / k).toFloat()
    }
    private fun withGrain(clean: IntArray, sd: Float): IntArray {
        val rnd = java.util.Random(7)
        return IntArray(clean.size) {
            val p = clean[it]
            fun c(v: Int) = (v + rnd.nextGaussian() * sd).toInt().coerceIn(0, 255)
            AColor.rgb(c(AColor.red(p)), c(AColor.green(p)), c(AColor.blue(p)))
        }
    }

    @Test
    fun measuresGrain() {
        val clean = pixels(person(Look()))
        val n0 = estimateNoise(clean, n, n); val n6 = estimateNoise(withGrain(clean, 6f), n, n)
        println("grain: clean $n0, with sd 6: $n6")
        assertTrue("clean drawing has almost no grain: $n0", n0 < 1.5f)
        // Grain of sd 6 in each channel is sd 4.5 in brightness (the luma weights' root-square-sum is 0.75).
        assertEquals("grain is measured", 4.5f, n6, 1f)
    }

    @Test
    fun removesGrainButNotDetail() {
        val clean = pixels(person(Look()))
        val noisy = withGrain(clean, 6f)
        val before = faceRms(noisy, clean)
        for (lv in EnhanceLevel.entries) {
            val out = noisy.copyOf(); reduceNoise(out, n, n, estimateNoise(noisy, n, n), lv.amount)
            val after = faceRms(out, clean)
            println("${lv.label}: grain in face ${"%.2f".format(before)} -> ${"%.2f".format(after)}")
            assertTrue("${lv.label} removes grain: $before -> $after", after < before * (1f - 0.45f * lv.amount))
        }
        // A clean photo is left exactly as it is.
        val out = clean.copyOf(); reduceNoise(out, n, n, estimateNoise(clean, n, n), 1f)
        assertTrue(out.contentEquals(clean))
        // Eyes stay crisp: dark pupil against the white of the eye keeps its contrast.
        val strong = noisy.copyOf(); reduceNoise(strong, n, n, estimateNoise(noisy, n, n), 1f)
        val e = Bitmap.createBitmap(strong, n, n, Bitmap.Config.ARGB_8888)
        val e0 = person(Look())
        val pupil0 = mean(e0, 0.425f, 0.435f, 0.37f, 0.38f); val pupil = mean(e, 0.425f, 0.435f, 0.37f, 0.38f)
        assertEquals("pupil stays dark", pupil0, pupil, 12f)
    }

    @Test
    fun sharpensEdgesButNotFlatAreas() {
        val clean = pixels(person(Look()))
        val out = clean.copyOf(); sharpen(out, n, n, 0f, 1f)
        // Background and smooth skin barely change; the edge between hair and forehead gets more contrast.
        val bg = Bitmap.createBitmap(out, n, n, Bitmap.Config.ARGB_8888)
        assertEquals(255f, mean(bg, 0.02f, 0.12f, 0.02f, 0.12f), 1f)
        val changed = faceRms(out, clean)
        println("sharpen: face rms change ${"%.2f".format(changed)}")
        assertTrue("sharpening is slight: $changed", changed in 0.05f..4f)
        // Grain isn't sharpened: on a grainy photo, flat skin gets no grainier.
        val noisy = withGrain(clean, 6f); val ns = noisy.copyOf(); sharpen(ns, n, n, estimateNoise(noisy, n, n), 1f)
        val growth = faceRms(ns, clean) / faceRms(noisy, clean)
        println("sharpen on grain: ${"%.2f".format(growth)}x")
        assertTrue("grain barely grows: $growth", growth < 1.12f)
    }
}
