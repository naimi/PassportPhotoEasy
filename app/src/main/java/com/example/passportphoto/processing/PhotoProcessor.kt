package com.example.passportphoto.processing

import android.graphics.Bitmap
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import javax.inject.Inject

/** The image processing the ViewModel needs, behind an interface so tests can replace ML Kit. */
interface PhotoProcessor {
    suspend fun measureHead(photo: Bitmap): HeadMeasure?
    /** The framed crop with the chosen edits applied. */
    suspend fun finalCrop(input: CropInput): FinalCrop
    /** The same crop before any edits. */
    fun plainCrop(input: CropInput): Bitmap
    fun analyze(result: Bitmap, plain: Bitmap, cheekDiff: Float?, closeUp: Boolean): List<Check>
    fun renderPrintSheet(photo: Bitmap, spec: PhotoSpec, fourUp: Boolean): Bitmap
}

class MlKitPhotoProcessor @Inject constructor() : PhotoProcessor {
    override suspend fun measureHead(photo: Bitmap) = com.example.passportphoto.processing.measureHead(photo)

    override suspend fun finalCrop(input: CropInput): FinalCrop {
        val edits = input.edits
        return finalCrop(
            input.source, input.crop.offset, input.scale, input.crop.frameWidth, input.frameHeight,
            edits.whiten, if (edits.enhance) edits.level else null, straighten = edits.enhance,
        )
    }

    override fun plainCrop(input: CropInput) =
        capSize(cropFrame(input.source, input.crop.offset, input.scale, input.crop.frameWidth, input.frameHeight))

    override fun analyze(result: Bitmap, plain: Bitmap, cheekDiff: Float?, closeUp: Boolean) =
        com.example.passportphoto.processing.analyze(result, plain, cheekDiff, closeUp)

    override fun renderPrintSheet(photo: Bitmap, spec: PhotoSpec, fourUp: Boolean) =
        com.example.passportphoto.processing.renderPrintSheet(photo, spec, fourUp)
}
