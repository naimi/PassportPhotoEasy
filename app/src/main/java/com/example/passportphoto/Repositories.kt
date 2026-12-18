package com.example.passportphoto

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri

/** Reads photos. Owns the Context so the ViewModel doesn't have to. */
interface ImageRepository {
    /** Throws if the photo can't be opened. */
    fun decode(uri: Uri): Bitmap
    /** When the photo was taken (EXIF), or null if unknown. */
    fun photoDate(uri: Uri): Long?
}

class AndroidImageRepository(context: Context) : ImageRepository {
    private val ctx = context.applicationContext
    override fun decode(uri: Uri) = decode(ctx, uri)
    override fun photoDate(uri: Uri) = photoDate(ctx, uri)
}

/** Choices remembered between launches. */
interface SettingsRepository {
    fun loadSpec(): PhotoSpec
    fun saveSpec(spec: PhotoSpec)
}

class PrefsSettingsRepository(context: Context) : SettingsRepository {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    override fun loadSpec(): PhotoSpec {
        // Earlier versions stored these older names.
        val name = when (val n = prefs.getString("spec", null)) {
            "US passport" -> US_PASSPORT.name
            "Indian passport (abroad)" -> INDIA_PASSPORT_ABROAD.name
            else -> n
        }
        return SPECS.firstOrNull { it.name == name } ?: SPECS.first()
    }

    override fun saveSpec(spec: PhotoSpec) = prefs.edit().putString("spec", spec.name).apply()
}
