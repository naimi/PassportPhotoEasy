package com.example.passportphoto.ui

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.Look
import com.example.passportphoto.model.STANDARD_50X70
import com.example.passportphoto.model.US_PASSPORT
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the example person (every guideline-card look, and each document's layout) into one contact sheet, so drawing
 * changes can be checked on a computer: ./gradlew :app:testDebugUnitTest --tests '*DrawingPreviewTest*'
 * Output: app/build/drawing-preview/sheet.png
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DrawingPreviewTest {
    @Test
    fun renderSheet() {
        val cards = (US_PASSPORT.guide + INDIA_PASSPORT_ABROAD.guide).flatMap { it.cards }.distinctBy { it.look }
        val tiles = listOf(US_PASSPORT to Look(), INDIA_PASSPORT_ABROAD to Look(), STANDARD_50X70 to Look()) +
            cards.map { US_PASSPORT to it.look }
        val cell = 400f; val cols = 4; val rows = (tiles.size + cols - 1) / cols
        val sheet = ImageBitmap((cell * cols).toInt(), (cell * rows).toInt())
        CanvasDrawScope().draw(Density(2.5f), LayoutDirection.Ltr, Canvas(sheet), Size(cell * cols, cell * rows)) {
            tiles.forEachIndexed { i, (spec, look) ->
                val th = cell * 0.94f; val cw = th * spec.aspect          // every size here is square or taller than wide
                translate((i % cols) * cell + (cell - cw) / 2f, (i / cols) * cell + (cell - th) / 2f) {
                    drawRect(androidx.compose.ui.graphics.Color.White, Offset.Zero, Size(cw, th))
                    val inner = CanvasDrawScope()
                    drawIntoCanvas { c -> inner.draw(this, layoutDirection, c, Size(cw, th)) { drawExamplePerson(spec, look); if (i < 3) drawFramingGuide(spec, true) } }
                }
            }
        }
        val dir = File("build/drawing-preview").apply { mkdirs() }
        File(dir, "sheet.png").outputStream().use { sheet.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        // One large face, to check the details.
        val big = ImageBitmap(900, 900)
        CanvasDrawScope().draw(Density(2.5f), LayoutDirection.Ltr, Canvas(big), Size(900f, 900f)) {
            drawRect(androidx.compose.ui.graphics.Color.White); drawExamplePerson(US_PASSPORT)
        }
        File(dir, "face.png").outputStream().use { big.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("Wrote ${File(dir, "sheet.png").absolutePath}: ${tiles.size} drawings")
    }
}
