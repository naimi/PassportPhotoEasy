package com.example.passportphoto.model

/** Measured positions as fractions of the photo height from the top. */
data class HeadMeasure(
    val top: Float, val chin: Float, val eyes: Float,
    val cheekDiff: Float? = null,   // brightness difference between the cheeks, relative to their average (0 = even)
    val eyesOpen: Float? = null,    // lower of the two eye-open probabilities (0–1)
    val smiling: Float? = null,     // smiling probability (0–1)
    val roll: Float = 0f, val yaw: Float = 0f, val pitch: Float = 0f,   // head angles in degrees
    val centerX: Float = 0.5f,      // face centre, as a fraction of the width
) {
    val head get() = chin - top
    val eyesFromBottom get() = 1f - eyes
}
