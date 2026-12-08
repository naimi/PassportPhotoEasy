package com.example.passportphoto

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel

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
    var whiten by mutableStateOf(false)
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
}
