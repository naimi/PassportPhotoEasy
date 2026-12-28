package com.example.passportphoto.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.example.passportphoto.R
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.Sections
import com.example.passportphoto.model.US_PASSPORT
import com.example.passportphoto.processing.EnhanceLevel
import com.example.passportphoto.processing.analyze
import com.example.passportphoto.processing.headChecks
import com.example.passportphoto.processing.photoChecks
import com.example.passportphoto.processing.poseChecks
import com.example.passportphoto.processing.renderPrintSheet
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the screens that need no camera and show no real faces (the example photo is AI-generated) at Pixel 7 size, for the
 * README. Writes PNG files to app/build/screenshots; copy them to docs/screenshots to update the README.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h892dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun shoot(name: String, content: @Composable () -> Unit) {
        compose.setContent { AppTheme(content) }
        compose.waitForIdle()
        // Draw the window's view straight into a bitmap (the test environment can't copy pixels from the screen).
        val v = compose.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle { v.draw(android.graphics.Canvas(b)) }
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun choose() = shoot("choose") { ChooseScreen(US_PASSPORT, {}, {}) }
    @Test fun takePhoto() = shoot("take-photo") { StartScreen(US_PASSPORT, {}, {}, {}, {}) }
    @Test fun guidelines() = shoot("guidelines") { GuidelinesScreen(US_PASSPORT, US_PASSPORT.guide.first().id) {} }

    @Test fun review() {
        val photo = croppedExample()
        val spec = US_PASSPORT
        val checks = headChecks(exampleHead, spec) + poseChecks(exampleHead, spec) +
            photoChecks(spec, exampleHead, photo, fromCamera = true, taken = null) + analyze(photo)
        shoot("review") {
            ReviewScreen(
                spec = spec, result = photo, checks = checks, busy = false, whiten = false, segFailed = false, segMsg = null,
                ticked = spec.manualChecks.indices.toSet(), onTick = { _, _ -> }, manual = spec.manualChecks,
                onWhiten = {}, onGuide = {}, onBack = {}, onNext = {}, retakeLabel = "Retake", onRetake = {},
                enhance = false, onEnhance = {}, level = EnhanceLevel.MEDIUM, onLevel = {}, original = null,
            )
        }
    }

    @Test fun save() {
        val sheet = renderPrintSheet(croppedExample(), US_PASSPORT)
        shoot("save") {
            SaveScreen(
                spec = US_PASSPORT, canSave = true, bgFailed = false, saved = emptyMap(), sheet = sheet, fourUp = false,
                onFourUp = {}, onSaveDigital = {}, onSavePrint = {}, onOpen = {}, onShare = {},
                onGuide = {}, onBack = {}, onStartOver = {},
            )
        }
    }

    // Not in the README: the Indian passport's screens, to check its taller, closer framing by eye.
    @Test fun startIndia() = shoot("india-start") { StartScreen(INDIA_PASSPORT_ABROAD, {}, {}, {}, {}) }
    @Test fun sizeIndia() = shoot("india-size") { GuidelinesScreen(INDIA_PASSPORT_ABROAD, Sections.SIZE) {} }

    @Test fun reviewIndia() {
        val spec = INDIA_PASSPORT_ABROAD; val photo = croppedExample(spec)
        val head = exampleHead.copy(top = spec.ovalTop, chin = spec.chin, eyes = 0.47f)
        val checks = headChecks(head, spec) + poseChecks(head, spec) +
            photoChecks(spec, head, photo, fromCamera = true, taken = null, whole = croppedExample(), wholeHead = exampleHead) + analyze(photo, closeUp = spec.closeUp)
        shoot("india-review") {
            ReviewScreen(
                spec = spec, result = photo, checks = checks, busy = false, whiten = false, segFailed = false, segMsg = null,
                ticked = emptySet(), onTick = { _, _ -> }, manual = spec.manualChecks,
                onWhiten = {}, onGuide = {}, onBack = {}, onNext = {}, retakeLabel = "Retake", onRetake = {},
                enhance = false, onEnhance = {}, level = EnhanceLevel.MEDIUM, onLevel = {}, original = null,
            )
        }
    }

    @Test fun saveIndia() {
        val spec = INDIA_PASSPORT_ABROAD
        val sheet = renderPrintSheet(croppedExample(spec), spec)
        shoot("india-save") {
            SaveScreen(
                spec = spec, canSave = true, bgFailed = false, saved = emptyMap(), sheet = sheet, fourUp = false,
                onFourUp = {}, onSaveDigital = {}, onSavePrint = {}, onOpen = {}, onShare = {},
                onGuide = {}, onBack = {}, onStartOver = {},
            )
        }
    }

    /**
     * Where the head sits in croppedExample(). ML Kit can't run in this test, so the face values are typed in for the
     * example photo; the resolution, background, lighting and sharpness checks run on the real pixels.
     */
    private val exampleHead = HeadMeasure(
        top = US_PASSPORT.ovalTop, chin = US_PASSPORT.chin, eyes = EYES_IN_CROP, eyesOpen = 0.95f, smiling = 0.05f,
    )

    /** The AI-generated example photo, cropped so the hair and chin land where the document's rules want them. */
    private fun croppedExample(spec: PhotoSpec = US_PASSPORT): Bitmap {
        val photo = BitmapFactory.decodeResource(compose.activity.resources, R.drawable.example_photo)
        val size = 1000; val width = (size * spec.aspect).toInt()
        val k = (spec.chin - spec.ovalTop) * size / ((PHOTO_CHIN - PHOTO_TOP) * photo.height)
        val w = photo.width * k; val h = photo.height * k
        val left = width / 2f - PHOTO_CENTER_X * w; val top = spec.chin * size - PHOTO_CHIN * h
        val out = Bitmap.createBitmap(width, size, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(photo, null, RectF(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return out
    }

    private companion object {
        // Same measurements of R.drawable.example_photo as ExamplePhoto in HeadGuide.kt.
        const val PHOTO_TOP = 0.0415f; const val PHOTO_CHIN = 0.6126f; const val PHOTO_CENTER_X = 0.501f
        const val EYES_IN_CROP = 0.42f
    }
}
