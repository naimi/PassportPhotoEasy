package com.example.passportphoto.data

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import com.example.passportphoto.model.DigitalExport
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

// Reading and saving image files. The app goes through ImageRepository, which keeps this off the main thread.

fun decode(ctx: Context, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        if (max(info.size.width, info.size.height) > 4096) dec.setTargetSampleSize(2)
    }

/** Write a photo just taken to the app's cache, replacing the previous one. Returns null if that failed. */
fun saveShot(ctx: Context, jpeg: ByteArray, rotation: Int): Uri? = try {
    val file = File(File(ctx.cacheDir, "images").apply { mkdirs() }, "shot.jpg")
    file.writeBytes(jpeg)
    setRotation(file, rotation)
    Uri.fromFile(file)
} catch (e: IOException) { null }

/** Make sure the JPEG's rotation tag matches what CameraX reports; only rewrites the file if it doesn't. */
private fun setRotation(file: File, degrees: Int) {
    val want = when (degrees) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }
    val exif = ExifInterface(file.path)
    val has = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    if (has == want || (has == ExifInterface.ORIENTATION_UNDEFINED && want == ExifInterface.ORIENTATION_NORMAL)) return
    exif.setAttribute(ExifInterface.TAG_ORIENTATION, want.toString())
    exif.saveAttributes()
}

/** A digital file ready to save: the JPEG bytes and its pixel size. */
class DigitalFile(val bytes: ByteArray, val width: Int, val height: Int) { val kb get() = (bytes.size + 999) / 1000 }

/**
 * Scale the photo so its long side is exactly `ex.longSide` px, then encode it as JPEG at the highest quality
 * (95 down to 50) that fits under `ex.maxKb`. Aims 5% under the limit, since portals differ on whether a KB is
 * 1000 or 1024 bytes. Returns null if even the lowest quality is too big.
 */
fun encodeDigital(c: Bitmap, ex: DigitalExport): DigitalFile? {
    val k = ex.longSide.toFloat() / max(c.width, c.height)
    val w = ex.width ?: (c.width * k).roundToInt()
    val h = if (ex.width != null) ex.longSide else (c.height * k).roundToInt()
    val b = if (w == c.width && h == c.height) c else Bitmap.createScaledBitmap(c, w, h, true)
    val limit = ex.maxKb?.let { it * 1000 * 95 / 100 }
    var q = 95
    while (true) {
        val bytes = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray()
        if (limit == null || bytes.size <= limit) return DigitalFile(bytes, w, h)
        if (q <= 50) return null
        q -= 5
    }
}

fun savePhoto(ctx: Context, c: Bitmap, ex: DigitalExport): Pair<DigitalFile, Uri>? {
    val f = encodeDigital(c, ex) ?: return null
    val tag = ex.label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    return saveBytes(ctx, f.bytes, "passport-photo-$tag-${System.currentTimeMillis()}.jpg")?.let { f to it }
}

// Date the photo was taken, from its EXIF data (gallery photos), or null if it has none.
fun photoDate(ctx: Context, uri: Uri): Long? = try {
    ctx.contentResolver.openInputStream(uri)?.use { input ->
        val ex = android.media.ExifInterface(input)
        val t = ex.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: ex.getAttribute(android.media.ExifInterface.TAG_DATETIME) ?: return@use null
        java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).parse(t)?.time
    }
} catch (e: Exception) { null }

fun isDebugBuild(ctx: Context) = ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

// Debug builds only (see caller): writes the inputs and output of a save into the app's test folder,
// <external files>/tests/, so the batch test can re-run them. Same timestamp ties the three files together:
//   tests/app-<t>.jpg                     full original photo (batch test input)
//   tests/out-app/app-<t>_before.jpg      framed crop without background replacement
//   tests/out-app/app-<t>_after.jpg       what was saved to the gallery
fun saveTestCopies(ctx: Context, original: Bitmap, before: Bitmap, after: Bitmap) {
    try {
        val dir = File(ctx.getExternalFilesDir(null), "tests"); val out = File(dir, "out-app").apply { mkdirs() }
        val t = System.currentTimeMillis()
        fun put(b: Bitmap, f: File) = f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        put(original, File(dir, "app-$t.jpg"))
        put(before, File(out, "app-${t}_before.jpg"))
        put(after, File(out, "app-${t}_after.jpg"))
    } catch (e: Exception) { /* test copies are best-effort */ }
}

fun saveJpeg(ctx: Context, bmp: Bitmap, name: String): Uri? =
    saveBytes(ctx, java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray(), name)

/** Write ready-made JPEG bytes to Pictures/PassportPhoto. Returns the saved image, or null if it failed. */
fun saveBytes(ctx: Context, bytes: ByteArray, name: String): Uri? {
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PassportPhoto")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
    val ok = try { ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes); true } ?: false } catch (e: Exception) { false }
    if (!ok) ctx.contentResolver.delete(uri, null, null)
    return uri.takeIf { ok }
}

/** Open a saved image in the phone's gallery app. */
fun openImage(ctx: Context, uri: Uri) = try {
    ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
} catch (e: ActivityNotFoundException) {
    Toast.makeText(ctx, "No app found to open the photo", Toast.LENGTH_LONG).show()
}

/** Share a saved image through the system share sheet. */
fun shareImage(ctx: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, "Share photo"))
}
