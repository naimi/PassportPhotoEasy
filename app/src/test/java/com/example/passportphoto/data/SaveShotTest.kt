package com.example.passportphoto.data

import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SaveShotTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val jpeg = ByteArrayOutputStream()
        .also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()

    @Test fun `the photo is saved with its rotation`() {
        val file = File(saveShot(ctx, jpeg, 90)!!.path!!)
        val exif = ExifInterface(file.path)
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
    }

    @Test fun `a photo that can't be written gives null`() {
        File(ctx.cacheDir, "images").writeText("a file where the folder should be")
        assertNull(saveShot(ctx, jpeg, 0))
    }
}
