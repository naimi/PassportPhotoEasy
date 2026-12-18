package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Straighten head" turns the photo the right way, around the point between the eyes, and leaves no empty corners. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StraightenTest {
    private val n = 400

    private fun eyes(lx: Float, ly: Float, rx: Float, ry: Float): Bitmap {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.rgb(200, 200, 200))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        c.drawCircle(lx, ly, 10f, p); c.drawCircle(rx, ry, 10f, p)
        return b
    }

    /** Centre of the dark pixels in one half of the image. */
    private fun dot(b: Bitmap, right: Boolean): PointF {
        var sx = 0f; var sy = 0f; var k = 0
        for (y in 0 until n) for (x in (if (right) n / 2 else 0) until (if (right) n else n / 2)) {
            if (Color.red(b.getPixel(x, y)) < 60) { sx += x; sy += y; k++ }
        }
        return PointF(sx / k, sy / k)
    }

    @Test
    fun levelsTheEyesEitherWay() {
        for ((ly, ry) in listOf(190f to 210f, 212f to 188f)) {
            val b = eyes(150f, ly, 250f, ry)
            val roll = eyeAngle(250f, ry, 150f, ly)            // order of the eyes doesn't matter
            val out = cropFrameTurned(b, Offset.Zero, 1f, n.toFloat(), n.toFloat(), n, n, -roll, PointF(200f, (ly + ry) / 2f))
            val l = dot(out, false); val r = dot(out, true)
            println("roll ${"%.1f".format(roll)}°: eyes now at y ${"%.1f".format(l.y)} and ${"%.1f".format(r.y)}")
            assertEquals("eyes level", l.y, r.y, 1.5f)
            assertEquals("eye height kept", (ly + ry) / 2f, (l.y + r.y) / 2f, 1.5f)
            // Corners are filled from the photo's edge, never left empty.
            for ((x, y) in listOf(0 to 0, n - 1 to 0, 0 to n - 1, n - 1 to n - 1)) assertEquals(255, Color.alpha(out.getPixel(x, y)))
        }
    }
}
