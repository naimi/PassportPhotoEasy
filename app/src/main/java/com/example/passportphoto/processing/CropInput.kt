package com.example.passportphoto.processing

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import com.example.passportphoto.model.PhotoSpec

/** Where the photo sits in the crop frame. `offset` and `frameWidth` are in screen pixels. */
data class CropState(val zoom: Float = 1f, val offset: Offset = Offset.Zero, val frameWidth: Float = 0f)

/** Optional edits chosen on the Review step. */
data class Edits(
    val whiten: Boolean = false,
    val enhance: Boolean = false,       // light and color correction
    val level: EnhanceLevel = EnhanceLevel.MEDIUM,
)

/** Everything the final crop is made from. When this changes, the photo is cropped and checked again. */
data class CropInput(val source: Bitmap, val crop: CropState, val edits: Edits, val spec: PhotoSpec) {
    val frameHeight get() = crop.frameWidth / spec.aspect
    /** Screen pixels per photo pixel. */
    val scale get() = coverScale(source, crop.frameWidth, frameHeight) * crop.zoom
}
