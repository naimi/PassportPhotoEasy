package com.example.passportphoto.ui

import android.graphics.Bitmap
import com.example.passportphoto.data.SavedImage
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.processing.Check
import com.example.passportphoto.processing.CropInput
import com.example.passportphoto.processing.CropState
import com.example.passportphoto.processing.Edits

enum class Step { CHOOSE, START, CAMERA, ADJUST, REVIEW, SAVE }

/** Key for a saved print sheet in PhotoUiState.saved; digital photos use their export's label. */
fun printKey(fourUp: Boolean) = "print-$fourUp"

/** The print sheet shown on Save, and the layout it was made with. */
data class PrintSheet(val image: Bitmap, val fourUp: Boolean)

/** Progress of the automatic framing. Kept apart from CropState so changing it never re-runs the checks. */
data class FramingState(
    val needsCenter: Boolean = false,   // center the photo as soon as the frame has been measured
    val framed: Boolean = false,        // automatic framing has finished for this photo
    val autoNext: Boolean = false,      // new photo: go straight to Review if the framing passes
)

/** Everything about the photo in progress. Immutable: only PhotoViewModel makes new versions of it. */
data class PhotoUiState(
    val spec: PhotoSpec,                // chosen document or size
    val step: Step = Step.CHOOSE,
    val guide: String? = null,          // open guideline section, or null

    // Camera settings, remembered between launches.
    val voice: Boolean = false,         // spoken hints
    val autoCapture: Boolean = true,    // take the photo by itself once the pose is good
    val openingShot: Boolean = false,   // a photo just taken is being saved and opened

    // Photo and crop.
    val source: Bitmap? = null,
    val fromCamera: Boolean = false,    // where the current photo came from, for Retake
    val takenAt: Long? = null,          // when a gallery photo was taken (EXIF), if known
    val crop: CropState = CropState(),
    val framing: FramingState = FramingState(),
    val edits: Edits = Edits(),

    // Latest analysis of the crop.
    val result: Bitmap? = null,
    val original: Bitmap? = null,       // the crop before any edits, for press-and-hold compare
    val head: HeadMeasure? = null,
    val checks: List<Check> = emptyList(),
    val segFailed: Boolean = false,
    val segMsg: String? = null,         // why the white background wasn't applied, if it wasn't
    val busy: Boolean = false,

    // Review and Save choices.
    val ticked: Set<Int> = emptySet(),
    val fourUp: Boolean = false,
    val printSheet: PrintSheet? = null,                // only while on Save
    val saving: Boolean = false,
    val saved: Map<String, SavedImage> = emptyMap(),   // what's been saved from the current result, by button
    val savedFrom: CropInput? = null,                  // the framing and edits the saved images were made from

    val events: List<UiEvent> = emptyList(),           // one-off events the UI hasn't handled yet, oldest first
) {
    /** Null until there is a photo and the frame has been measured. */
    val cropInput get() = if (source != null && crop.frameWidth > 0f) CropInput(source, crop, edits, spec) else null
    val scale get() = cropInput?.scale ?: 1f
    val zoomedOut get() = crop.zoom <= 1.01f
    /** A white background was asked for but couldn't be made, so the photo shouldn't be saved. */
    val backgroundFailed get() = edits.whiten && segFailed
    val canSave get() = result != null && !busy && !backgroundFailed && !saving
    val retakeLabel get() = if (fromCamera) "Retake" else "Choose another"

    /** "Check these yourself": the spec's own items plus things the app can't check itself for this photo. */
    val manualChecks get() = spec.manualChecks +
        (if (!fromCamera && takenAt == null) listOf("Taken in the last 6 months") else emptyList()) +
        (if (!fromCamera) listOf("No filters, editing, or AI") else emptyList())
}
