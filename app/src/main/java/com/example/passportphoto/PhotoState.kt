package com.example.passportphoto

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel

/** An image saved to the gallery, and a short description such as "600 × 600 px, 180 KB". */
data class SavedImage(val uri: Uri, val info: String)

/**
 * Everything about the photo in progress. Lives in a ViewModel so it survives the activity being rebuilt
 * (dark-mode switch, font size or language change, folding a foldable), not just rotation.
 */
class PhotoState : ViewModel() {
    var step by mutableStateOf(Step.CHOOSE)
    var guide by mutableStateOf<String?>(null)        // open guideline section, or null

    // Photo and crop.
    var bmp by mutableStateOf<Bitmap?>(null)
    var zoom by mutableFloatStateOf(1f)
    var off by mutableStateOf(Offset.Zero)
    var frame by mutableFloatStateOf(0f)
    var needsCenter by mutableStateOf(false)
    var framed by mutableStateOf(false)                // automatic framing has finished for this photo
    var autoNext by mutableStateOf(false)              // new photo: go straight to Review if the framing passes
    var whiten by mutableStateOf(false)
    var enhance by mutableStateOf(false)               // optional light and colour correction
    var enhanceLevel by mutableStateOf(EnhanceLevel.MEDIUM)
    var original by mutableStateOf<Bitmap?>(null)      // the crop before any edits, for press-and-hold compare
    var fromCamera by mutableStateOf(false)            // where the current photo came from, for Retake
    var takenAt by mutableStateOf<Long?>(null)         // when a gallery photo was taken (EXIF), if known

    // Latest analysis of the crop.
    var result by mutableStateOf<Bitmap?>(null)
    var segFailed by mutableStateOf(false)
    var segMsg by mutableStateOf<String?>(null)       // why the white background wasn't applied, if it wasn't
    var head by mutableStateOf<HeadMeasure?>(null)
    var checks by mutableStateOf(listOf<Check>())
    var busy by mutableStateOf(false)

    // Review and Save choices.
    val ticked = mutableStateListOf<Int>()
    var fourUp by mutableStateOf(false)
    var savedFrom: List<Any?> = emptyList()           // the framing and edits the saved images were made from
    val saved = mutableStateMapOf<String, SavedImage>()  // what's been saved from the current result, by button
}
