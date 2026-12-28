package com.example.passportphoto.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.example.passportphoto.data.encodeDigital
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.US_PASSPORT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Indian passport's close framing: one 35 × 45 mm photo, face 80–85% of the height, 630 × 810 px when digital. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class IndiaPhotoTest {
    private val india = INDIA_PASSPORT_ABROAD
    private fun head(size: Float, chin: Float) = HeadMeasure(top = chin - size, chin = chin, eyes = chin - size * 0.47f)
    private fun sizeStatus(size: Float) = headChecks(head(size, 0.88f), india).single().status

    @Test fun `the whole official head range passes, and only just outside it is a warning`() {
        for (pct in 80..85) assertEquals("$pct%", Status.PASS, sizeStatus(pct / 100f))
        for (pct in listOf(78, 79, 86, 87)) assertEquals("$pct%", Status.CHECK, sizeStatus(pct / 100f))
        for (pct in listOf(60, 77)) assertEquals("$pct%", Status.FIX, sizeStatus(pct / 100f))
    }

    @Test fun `US head size limits are as before`() {
        fun status(pct: Int) = headChecks(head(pct / 100f, 0.72f), US_PASSPORT).first().status
        assertEquals(listOf(Status.FIX, Status.CHECK, Status.CHECK, Status.PASS, Status.PASS, Status.CHECK, Status.CHECK, Status.FIX),
            listOf(49, 50, 52, 53, 66, 67, 69, 70).map(::status))
    }

    @Test fun `the digital photo is exactly 630 by 810, whatever the crop's rounding`() {
        for ((w, h) in listOf(933 to 1200, 934 to 1200, 500 to 643, 389 to 500)) {
            val f = encodeDigital(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888), india.digital.single())!!
            val saved = BitmapFactory.decodeByteArray(f.bytes, 0, f.bytes.size)
            assertEquals(630 to 810, saved.width to saved.height)
            assertTrue(f.kb <= 250)
        }
    }

    private fun titles(chin: Float, shirt: Int, wholeChin: Float = 0.6f): List<Pair<Status, String>> {
        // The whole photo: skin-coloured neck just below the chin, then the top.
        val whole = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val wholeHead = head(0.35f, wholeChin)
        Canvas(whole).apply {
            drawColor(Color.WHITE)
            val p = Paint().apply { color = Color.rgb(200, 150, 120) }
            drawRect(450f, wholeChin * 1600, 750f, 1600f, p)
            drawRect(100f, (wholeChin + 0.25f * 0.35f) * 1600, 1100f, 1600f, p.apply { color = shirt })
        }
        val crop = Bitmap.createBitmap(whole, 300, 300, 560, 720)
        return photoChecks(india, head(0.825f, chin), crop, true, null, whole, wholeHead).map { it.status to it.title }
    }

    @Test fun `the top's colour is judged on the whole photo`() {
        assertTrue((Status.PASS to "Coloured top") in titles(0.86f, Color.rgb(40, 70, 150)))
        assertTrue((Status.FIX to "Top looks white") in titles(0.86f, Color.rgb(245, 245, 245)))
        assertTrue((Status.CHECK to "Can’t see your top") in titles(0.86f, Color.BLUE, wholeChin = 0.95f))
    }

    @Test fun `hair reaching both sides isn't taken for a dark background`() {
        fun background(color: Int): Status {
            val b = Bitmap.createBitmap(700, 900, Bitmap.Config.ARGB_8888)
            Canvas(b).apply { drawColor(color); drawOval(-20f, 35f, 720f, 1000f, Paint().apply { this.color = Color.rgb(40, 30, 25) }) }
            return analyze(b, closeUp = india.closeUp).single { it.title.startsWith("Background") }.status
        }
        assertEquals(Status.PASS, background(Color.WHITE))
        assertEquals(Status.CHECK, background(Color.rgb(195, 195, 195)))
        assertEquals(Status.FIX, background(Color.rgb(70, 90, 150)))
    }

    @Test fun `shoulders show when framed as the oval asks`() {
        assertTrue((Status.PASS to "Shoulders visible") in titles(india.chin, Color.BLUE))
        assertTrue((Status.FIX to "Shoulders not visible") in titles(0.96f, Color.BLUE))
    }

    @Test fun `the print sheet has at least the 2 copies needed`() = assertEquals(6, copiesPerSheet(india))
}
