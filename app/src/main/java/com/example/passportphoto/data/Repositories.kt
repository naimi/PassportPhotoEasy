package com.example.passportphoto.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.passportphoto.di.IoDispatcher
import com.example.passportphoto.model.DigitalExport
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.SPECS
import com.example.passportphoto.model.US_PASSPORT
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** An image saved to the gallery, and a short description such as "600 × 600 px, 180 KB". */
data class SavedImage(val uri: Uri, val info: String)

/** Reads and saves photos. Owns the Context so the ViewModel doesn't have to. Safe to call from the main thread. */
interface ImageRepository {
    /** Throws if the photo can't be opened. */
    suspend fun decode(uri: Uri): Bitmap
    /** When the photo was taken (EXIF), or null if unknown. */
    suspend fun photoDate(uri: Uri): Long?
    /** Keep a photo just taken, replacing the previous one. `rotation` is in degrees. Null if it couldn't be saved. */
    suspend fun saveShot(jpeg: ByteArray, rotation: Int): Uri?
    /** Save a digital photo to the gallery, or null if that failed. */
    suspend fun savePhoto(photo: Bitmap, export: DigitalExport): SavedImage?
    /** Save a print sheet with `copies` photos on it to the gallery, or null if that failed. */
    suspend fun savePrintSheet(sheet: Bitmap, copies: Int): SavedImage?
    /** Debug builds only, otherwise does nothing: keep a save's inputs and output for background testing. */
    suspend fun saveTestCopies(original: Bitmap, after: Bitmap, before: () -> Bitmap)
}

class AndroidImageRepository @Inject constructor(
    @ApplicationContext private val ctx: Context,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ImageRepository {
    override suspend fun decode(uri: Uri) = withContext(io) { decode(ctx, uri) }
    override suspend fun photoDate(uri: Uri) = withContext(io) { photoDate(ctx, uri) }

    override suspend fun saveShot(jpeg: ByteArray, rotation: Int) = withContext(io) { saveShot(ctx, jpeg, rotation) }

    override suspend fun savePhoto(photo: Bitmap, export: DigitalExport) = withContext(io) {
        savePhoto(ctx, photo, export)?.let { (file, uri) -> SavedImage(uri, "${file.width} × ${file.height} px, ${file.kb} KB") }
    }

    override suspend fun savePrintSheet(sheet: Bitmap, copies: Int) = withContext(io) {
        saveJpeg(ctx, sheet, "passport-photo-4x6-${copies}up-${System.currentTimeMillis()}.jpg")?.let { SavedImage(it, "4×6 print sheet") }
    }

    override suspend fun saveTestCopies(original: Bitmap, after: Bitmap, before: () -> Bitmap) = withContext(io) {
        if (isDebugBuild(ctx)) saveTestCopies(ctx, original, before(), after)
    }
}

/** Choices remembered between launches. */
interface SettingsRepository {
    fun loadSpec(): PhotoSpec
    fun saveSpec(spec: PhotoSpec)
    var voice: Boolean          // spoken hints in the camera
    var autoCapture: Boolean
}

class PrefsSettingsRepository @Inject constructor(@ApplicationContext context: Context) : SettingsRepository {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    override fun loadSpec(): PhotoSpec {
        // Earlier versions stored these older names.
        val name = when (val n = prefs.getString("spec", null)) {
            "US passport, visa & green card" -> US_PASSPORT.name
            "Indian passport (abroad)", "India – Passport & OCI card" -> INDIA_PASSPORT_ABROAD.name
            else -> n
        }
        return SPECS.firstOrNull { it.name == name } ?: SPECS.first()
    }

    override fun saveSpec(spec: PhotoSpec) = prefs.edit().putString("spec", spec.name).apply()

    override var voice: Boolean
        get() = prefs.getBoolean("voice", false)
        set(on) = prefs.edit().putBoolean("voice", on).apply()

    override var autoCapture: Boolean
        get() = prefs.getBoolean("auto", true)
        set(on) = prefs.edit().putBoolean("auto", on).apply()
}
