package com.example.passportphoto.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.example.passportphoto.model.US_PASSPORT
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
}
