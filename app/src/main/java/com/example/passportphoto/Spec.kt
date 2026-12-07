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
    val whiteShirt: Boolean = false,    // blends into a white background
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
    val smileAllowed: Boolean,      // false: the camera asks for a neutral expression
    val whiteBgNote: String,        // shown behind the ⓘ next to the white-background switch
    val digitalNote: String,        // subtitle of the "Digital photo" card on the Save screen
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
    smileAllowed = true,
    whiteBgNote = "The State Department rejects photos changed with software, filters, or AI, and hasn’t clearly said " +
        "whether background replacement is allowed. A real white wall is the safest choice.",
    digitalNote = "For online renewal. Square JPEG, up to 1200 px.",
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
            notes = listOf(
                "Selfies taken too close make your head the wrong size. Ask someone to take it, standing a few steps back.",
                "Stand, or sit on a stool or low-backed chair, so no chair back shows beside your shoulders.",
            ),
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

// Indian passport applied for abroad, through an Indian mission or VFS (e.g. VFS USA).
// Source: VFS USA "Checklist – Fresh Passport" PDF (photo specifications section), checked Dec 2026:
//   2 identical photos, 51 × 51 mm (2 × 2 in), preferably white background, taken within 6 months, shoulders visible,
//   no glasses, no flash reflection, coloured shirt to stand out from the white background, good light on the face.
// Embassy of India, Buenos Aires photo guidelines (2014 PDF): neutral expression, eyes open, no hair over the face,
//   head coverings must not hide the face, no photos from ordinary printers.
// NOT CONFIRMED: head size. The checklist gives none and the embassy page contradicts itself ("face 70–80% of the
//   photo, or one inch"). We reuse the US 50–69% / 56–69% ranges, which put a ~1 inch face in the frame.
// Applications made inside India (Passport Seva) may use a different, non-square size; not supported yet.
val INDIA_PASSPORT_ABROAD = PhotoSpec(
    name = "Indian passport (abroad)",
    smileAllowed = false,
    whiteBgNote = "Altered photos can be rejected, and Indian missions haven’t said whether background replacement is " +
        "allowed. A real white wall is the safest choice.",
    digitalNote = "For the online application at embassy.passportindia.gov.in. Check the portal’s upload limits.",
    sizeLabel = "2 in",
    summary = "2 × 2 in · white background · coloured top · no glasses",
    headMin = 0.50f, headMax = 0.69f,
    eyeMin = 0.56f, eyeMax = 0.69f,
    chin = 0.70f,
    pixelMin = 600, pixelMax = 1200,
    manualChecks = listOf(
        "Eyes open, neutral expression, no smile",
        "Facing the camera, head straight, shoulders visible",
        "No glasses, and no flash reflection",
        "Wearing a coloured top, not white",
        "Taken in the last 6 months",
        "No filters, editing, or AI",
    ),
    guide = listOf(
        GuideSection(
            Sections.SETUP, "Setting up",
            cards = listOf(
                GuideCard(true, "Plain white wall"),
                GuideCard(false, "Patterned or busy background", Look(busyBackground = true)),
                GuideCard(true, "Coloured top that stands out"),
                GuideCard(false, "White top that blends in", Look(whiteShirt = true)),
                GuideCard(true, "Even light, no flash glare"),
                GuideCard(false, "Shadows on face or wall", Look(shadow = true)),
            ),
            notes = listOf(
                "Ask someone to take the photo from a few steps back. Selfies taken too close make your head the wrong size.",
                "Applying inside India? The Passport Seva Kendra takes your photo at the appointment, so you don’t need one.",
                "Stand, or sit on a stool or low-backed chair, so no chair back shows beside your shoulders.",
            ),
        ),
        GuideSection(
            Sections.POSE, "Pose and expression",
            cards = listOf(
                GuideCard(true, "Neutral expression, mouth closed"),
                GuideCard(false, "Smiling", Look(smile = true)),
                GuideCard(false, "Head tilted", Look(tilt = 12f)),
                GuideCard(false, "Eyes closed", Look(eyesClosed = true)),
                GuideCard(false, "Hair covering the face", Look(hairOverEyes = true)),
                GuideCard(false, "Arm's-length selfie", Look(closeUp = true)),
            ),
            notes = listOf("Show your head and shoulders, centred and looking straight at the camera."),
        ),
        GuideSection(
            Sections.APPEARANCE, "Appearance",
            cards = listOf(
                GuideCard(false, "Glasses", Look(glasses = true)),
                GuideCard(false, "Headphones or earbuds", Look(headphones = true)),
            ),
            notes = listOf(
                "Head coverings must not hide any part of your face.",
                "Use a photo taken in the last 6 months.",
                "Don't use filters, editing apps, or AI.",
            ),
        ),
        GuideSection(
            Sections.SIZE, "Size and position", showDiagram = true,
            notes = listOf(
                "Photo: 51 × 51 mm (2 × 2 in).",
                "Head and shoulders visible, face centred.",
                "Head size isn't stated in the checklist. The app uses the same range as US photos, which most 2 × 2 in photos meet.",
            ),
        ),
        GuideSection(
            Sections.PRINTING, "Printing",
            notes = listOf(
                "You need 2 identical photos: one goes on the application form, one on the change-of-appearance form.",
                "Save the 2-photo print and order it as a regular 4×6 photo at a pharmacy or photo kiosk, then cut along the marks.",
                "Don't print photos on an ordinary home printer. Use photo paper.",
                "Don't staple the photos.",
            ),
        ),
    ),
)

val SPECS = listOf(US_PASSPORT, INDIA_PASSPORT_ABROAD)
