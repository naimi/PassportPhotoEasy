package com.example.passportphoto

// Everything country-specific lives here, so adding a document (e.g. Indian passport) means adding a PhotoSpec.
// All positions are fractions of the photo height. The app currently assumes a square photo.

/** How the example person is drawn on a guideline card. Defaults = a correct photo. */
data class Look(
    val busyBackground: Boolean = false,
    val shadow: Boolean = false,
    val closeUp: Boolean = false,       // arm's-length selfie: head too big
    val tilt: Float = 0f,
    val eyesClosed: Boolean = false,
    val smile: Boolean = false,         // natural, mouth closed
    val teeth: Boolean = false,         // big open smile
    val hairOverEyes: Boolean = false,
    val glasses: Boolean = false,
    val hat: Boolean = false,
    val headphones: Boolean = false,
)

data class GuideCard(val good: Boolean, val title: String, val look: Look = Look())

/** One section of the guidelines screen. `id` is what other screens link to. */
data class GuideSection(
    val id: String,
    val title: String,
    val cards: List<GuideCard> = emptyList(),
    val notes: List<String> = emptyList(),
    val showDiagram: Boolean = false,
)

object Sections { const val SETUP = "setup"; const val POSE = "pose"; const val APPEARANCE = "appearance"; const val SIZE = "size"; const val PRINTING = "printing" }

data class PhotoSpec(
    val name: String,
    val sizeLabel: String,          // printed on the diagram's dimension lines
    val summary: String,            // one line under the start-screen diagram
    val headMin: Float, val headMax: Float,   // chin to top of hair
    val eyeMin: Float, val eyeMax: Float,     // eyes, measured from the bottom
    val chin: Float,                // framing target for the chin line (from the top)
    val pixelMin: Int, val pixelMax: Int,
    val manualChecks: List<String>,
    val guide: List<GuideSection>,
) {
    val topHigh get() = chin - headMax   // top of hair for the biggest allowed head
    val topLow get() = chin - headMin    // top of hair for the smallest allowed head
    val ovalTop get() = (topHigh + topLow) / 2f
    val headLabel get() = "${pct(headMin)}–${pct(headMax)}%"
    val eyeLabel get() = "${pct(eyeMin)}–${pct(eyeMax)}%"
    fun headOk(m: HeadMeasure) = m.top > 0.005f && m.head in headMin..headMax
    fun eyesOk(m: HeadMeasure) = m.eyesFromBottom in eyeMin..eyeMax
    private fun pct(f: Float) = (f * 100).toInt()
}

// Sources: travel.state.gov passport photo requirements and online renewal photo page (checked Dec 2026).
// Head 1–1⅜ in of 2 in = 50–69%; eyes 1⅛–1⅜ in from the bottom = 56–69%.
val US_PASSPORT = PhotoSpec(
    name = "US passport",
    sizeLabel = "2 in",
    summary = "2 × 2 in · plain white background · no glasses",
    headMin = 0.50f, headMax = 0.69f,
    eyeMin = 0.56f, eyeMax = 0.69f,
    chin = 0.70f,
    pixelMin = 600, pixelMax = 1200,
    manualChecks = listOf(
        "Eyes open, mouth closed (a natural smile is fine)",
        "Facing the camera, head straight",
        "No glasses, hat, or headphones",
        "Taken in the last 6 months",
        "No filters, editing, or AI",
    ),
    guide = listOf(
        GuideSection(
            Sections.SETUP, "Setting up",
            cards = listOf(
                GuideCard(true, "Plain white or off-white wall"),
                GuideCard(false, "Patterned or busy background", Look(busyBackground = true)),
                GuideCard(true, "Even light on your face"),
                GuideCard(false, "Shadows on face or wall", Look(shadow = true)),
                GuideCard(true, "Someone else takes it"),
                GuideCard(false, "Arm's-length selfie", Look(closeUp = true)),
            ),
            notes = listOf("Selfies taken too close make your head the wrong size. Ask someone to take it, standing a few steps back."),
        ),
        GuideSection(
            Sections.POSE, "Pose and expression",
            cards = listOf(
                GuideCard(true, "Facing the camera, head straight"),
                GuideCard(false, "Head tilted", Look(tilt = 12f)),
                GuideCard(true, "Natural smile, mouth closed", Look(smile = true)),
                GuideCard(false, "Big smile showing teeth", Look(teeth = true)),
                GuideCard(false, "Eyes closed", Look(eyesClosed = true)),
                GuideCard(false, "Hair covering the eyes", Look(hairOverEyes = true)),
            ),
        ),
        GuideSection(
            Sections.APPEARANCE, "Appearance",
            cards = listOf(
                GuideCard(true, "Everyday clothes"),
                GuideCard(false, "Glasses", Look(glasses = true)),
                GuideCard(false, "Hat or head covering", Look(hat = true)),
                GuideCard(false, "Headphones or earbuds", Look(headphones = true)),
            ),
            notes = listOf(
                "Religious or medical head coverings are allowed with a signed statement.",
                "Use a photo taken in the last 6 months.",
                "Don't use filters, editing apps, or AI. Altered photos are rejected.",
            ),
        ),
        GuideSection(
            Sections.SIZE, "Size and position", showDiagram = true,
            notes = listOf(
                "Photo: 2 × 2 in (51 × 51 mm).",
                "Head: 1 to 1⅜ in (50–69% of the height), from chin to top of hair.",
                "Eyes: 1⅛ to 1⅜ in above the bottom edge (56–69%).",
                "Digital photo for online renewal: square JPEG, 600 to 1200 px, 54 KB to 10 MB.",
            ),
        ),
        GuideSection(
            Sections.PRINTING, "Printing",
            notes = listOf(
                "Save the 4×6 print and order it as a regular 4×6 photo at a pharmacy, photo kiosk, or online.",
                "If the shop asks, choose “fill” (not “fit”) so each photo prints at exactly 2 × 2 in.",
                "Cut along the grey marks. Use photo-quality paper, with no creases or marks on the photo.",
                "The 2-photo sheet has safe margins. On the 4-photo sheet the shop may trim about 1 mm off the outer edges.",
            ),
        ),
    ),
)
