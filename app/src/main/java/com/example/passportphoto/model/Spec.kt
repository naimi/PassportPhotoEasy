package com.example.passportphoto.model

// Everything country-specific lives here, so adding a document (e.g. Indian passport) means adding a PhotoSpec.
// All positions are fractions of the photo height. Photos can be any shape: width/height in mm gives the aspect.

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

/**
 * One digital file the Save screen offers. The photo is scaled so its long side is `longSide` px, then saved as a
 * JPEG at the highest quality that stays under `maxKb` (null = no limit). `width` is set for a tall photo that must be
 * exactly `width` × `longSide` px, so rounding in the crop can't make it a pixel off.
 */
data class DigitalExport(val label: String, val note: String, val longSide: Int, val maxKb: Int? = null, val width: Int? = null)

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
    val digital: List<DigitalExport>, // files offered under "Digital photo" on the Save screen
    val sizeLabel: String,          // printed on the diagram's width dimension line
    val heightLabel: String? = null, // printed on the height line; null = same as sizeLabel (square)
    val widthMm: Float = 50.8f, val heightMm: Float = 50.8f,
    val eyeCheck: Boolean = true,   // false: eye height isn't checked (ranges only used to draw the example)
    val headStrict: Boolean = true, // false: head size outside the range is a warning, not a failure (typical, not official)
    val sizeText: String = "2 × 2 in (51 × 51 mm)",   // shown under the start-screen diagram
    val forWhat: String = "",       // one line on the document picker: who it's for
    val keyRules: String = "",      // the rules that set this document apart, on its document picker card
    val country: String = "",       // group header on the document picker; "" for standard sizes
    val flag: String = "",          // emoji shown next to the country
    val shortName: String = "",     // card title under the country header; "" = name
    val summary: String,            // one line under the start-screen diagram
    val headMin: Float, val headMax: Float,   // chin to top of hair
    val eyeMin: Float, val eyeMax: Float,     // eyes, measured from the bottom
    val chin: Float,                // framing target for the chin line (from the top)
    val pixelMin: Int, val pixelMax: Int,
    val manualChecks: List<String>,  // always shown; the app adds "taken in 6 months" / "no editing" when it can't tell
    val colouredTop: Boolean = false,   // check the top isn't white (stands out from a white background)
    val shoulders: Boolean = false,     // check the shoulders are in the photo
    val guide: List<GuideSection>,
) {
    val aspect get() = widthMm / heightMm
    val closeUp get() = headMin >= 0.75f   // the head fills the photo, so hair often reaches both sides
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
    country = "United States", flag = "🇺🇸", shortName = "Passport",
    forWhat = "For a new passport or a renewal",
    keyRules = "Natural smile OK · no glasses",
    smileAllowed = true,
    whiteBgNote = "The State Department rejects photos changed with software, filters, or AI, and hasn’t clearly said " +
        "whether background replacement is allowed. A real white wall is the safest choice.",
    digital = listOf(DigitalExport("Online passport renewal", "For online renewal: square JPEG, 1200 × 1200 px.", 1200)),
    sizeLabel = "2 in",
    summary = "Plain white background · no glasses",
    headMin = 0.50f, headMax = 0.69f,
    eyeMin = 0.56f, eyeMax = 0.69f,
    chin = 0.70f,
    pixelMin = 600, pixelMax = 1200,
    manualChecks = listOf(
        "No glasses, hat, or headphones",
        "Mouth closed (a natural smile is fine)",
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
// Print: VFS USA "Adult checklist – Re-issue of passport" PDF, May 2026, checked Dec 2026: 2 identical photos, 35 × 45 mm,
//   white background, taken within 6 months, shoulders visible, no glasses, no flash reflection, coloured shirt to stand
//   out from the white background, good light on the face, ICAO compliant. The photo must also be uploaded.
//   (Its "Checklist – Fresh Passport" PDF still said 51 × 51 mm in Dec 2026; it doesn't mention the upload.)
// Digital: "Guidelines for ICAO Compliant Photographs for Passport Applications" PDF, linked from the Embassy of India in
//   Washington (indianembassyusa.gov.in), checked Dec 2026: 630 × 810 px (the same shape as 35 × 45 mm), face 80–85% of the
//   photo, white background, unaltered by software, mouth closed. "Face" is chin to top of hair, as a share of the height:
//   the approved adult samples in the Embassy of India, Berlin copy and in Passport Seva's guide for minors measure about
//   75–83% that way, with 1–4% above the hair. It gives no file size limit; 250 KB is what third-party guides report.
// Embassy of India, Buenos Aires photo guidelines (2014 PDF): neutral expression, eyes open, no hair over the face,
//   head coverings must not hide the face, no photos from ordinary printers.
// Eye height isn't stated, so it isn't checked; the range is only used to draw the example.
val INDIA_PASSPORT_ABROAD = PhotoSpec(
    name = "Indian passport",
    country = "India", flag = "🇮🇳", shortName = "Passport",
    forWhat = "For applying from abroad",
    keyRules = "Neutral face · coloured top · no glasses",
    smileAllowed = false,
    whiteBgNote = "India’s photo guidelines say photos must not be altered by software, so a replaced background may be " +
        "rejected. A real white wall is the safest choice.",
    digital = listOf(
        DigitalExport("Passport online application", "For the online application: JPEG, 630 × 810 px.", 810, maxKb = 250, width = 630),
    ),
    sizeText = "35 × 45 mm (1.38 × 1.77 in)",
    sizeLabel = "35 mm", heightLabel = "45 mm", widthMm = 35f, heightMm = 45f,
    summary = "White background · coloured top · no glasses",
    headMin = 0.80f, headMax = 0.85f,
    eyeMin = 0.46f, eyeMax = 0.59f, eyeCheck = false,
    chin = 0.86f,
    pixelMin = 810, pixelMax = 1200,
    manualChecks = listOf(
        "No glasses, and no flash reflection",
    ),
    colouredTop = true,
    shoulders = true,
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
                "Printed photo: 35 × 45 mm. Digital photo: 630 × 810 px. They're the same shape, so one photo works for both.",
                "Face: 80–85% of the photo's height, from chin to top of hair.",
                "Top of the shoulders visible, face centred.",
            ),
        ),
        GuideSection(
            Sections.PRINTING, "Printing",
            notes = listOf(
                "You need 2 identical photos: one goes on the application form, one on the change-of-appearance form.",
                "Save the 4×6 print and order it as a regular 4×6 photo at a pharmacy or photo kiosk, then cut along the lines.",
                "Don't print photos on an ordinary home printer. Use photo paper.",
                "Don't staple the photos.",
            ),
        ),
    ),
)

// A plain standard size, for forms that only state "2 × 2 in": general photo rules, no country-specific ones.
// Geometry reuses the common 2 × 2 in head (50–69%) and eye (56–69%) ranges; the guide tells people to check their form.
val STANDARD_2X2 = US_PASSPORT.copy(
    name = "2 × 2 in", country = "", flag = "", shortName = "Other 2 × 2 in form", keyRules = "",
    forWhat = "For documents not listed above",
    summary = "Plain white background",
    whiteBgNote = "Many offices reject photos changed with software, filters, or AI. A real white wall is the safest choice.",
    digital = listOf(DigitalExport("Digital photo", "Square JPEG, 1200 × 1200 px. Check your form for any file size limits.", 1200)),
    manualChecks = listOf("No glasses, hat, or headphones", "Neutral expression or a natural smile, mouth closed"),
    guide = US_PASSPORT.guide.map { sec ->
        when (sec.id) {
            Sections.APPEARANCE -> sec.copy(notes = listOf(
                "Use a recent photo.",
                "Don't use filters, editing apps, or AI.",
            ))
            Sections.SIZE -> sec.copy(notes = listOf(
                "Photo: 2 × 2 in (51 × 51 mm).",
                "Head about 50–69% of the height, chin to top of hair. This is the usual rule for 2 × 2 in photos; check your form for its exact rules.",
            ))
            else -> sec
        }
    },
)

// Size guidelines shared by the non-square standard sizes; head range filled in per size.
private fun standardSizeGuide(size: String, head: String) = STANDARD_2X2.guide.map { sec ->
    if (sec.id == Sections.SIZE) sec.copy(notes = listOf(
        "Photo: $size.",
        "Head typically $head of the height, chin to top of hair. Rules differ between forms, so check yours.",
    )) else sec
}

// Head ranges below are typical values for these sizes (not from one official source), so they're checked as
// warnings only (headStrict = false) and eye height isn't checked. Eye ranges are only used to draw the example.
val STANDARD_35X45 = STANDARD_2X2.copy(
    name = "35 × 45 mm", shortName = "", sizeText = "35 × 45 mm (1.38 × 1.77 in)",
    forWhat = "UK, Europe and many visa forms",
    summary = "Plain light background",
    digital = listOf(DigitalExport("Digital photo", "JPEG, 1200 px tall. Check your form for any file size limits.", 1200)),
    sizeLabel = "35 mm", heightLabel = "45 mm", widthMm = 35f, heightMm = 45f,
    // Head 29–36 mm of 45 mm: covers the UK (29–34 mm) and Schengen visa centres (32–36 mm). Oval aims ~72%.
    headMin = 0.64f, headMax = 0.80f, chin = 0.84f,
    eyeMin = 0.54f, eyeMax = 0.61f, eyeCheck = false, headStrict = false,
    pixelMin = 413,
    guide = standardSizeGuide("35 × 45 mm", "29–36 mm (64–80%): about 29–34 mm for the UK, 32–36 mm for Schengen visas"),
)
val STANDARD_50X70 = STANDARD_2X2.copy(
    name = "50 × 70 mm", shortName = "", sizeText = "50 × 70 mm (1.97 × 2.76 in)",
    forWhat = "For example Canada",
    summary = "Plain light background",
    digital = listOf(DigitalExport("Digital photo", "JPEG, 1200 px tall. Check your form for any file size limits.", 1200)),
    sizeLabel = "50 mm", heightLabel = "70 mm", widthMm = 50f, heightMm = 70f,
    headMin = 0.44f, headMax = 0.51f, chin = 0.68f,     // head 31–36 mm of 70 mm
    eyeMin = 0.55f, eyeMax = 0.61f, eyeCheck = false, headStrict = false,
    pixelMin = 591,
    guide = standardSizeGuide("50 × 70 mm", "31–36 mm (44–51%)"),
)

/**
 * Framing used on the camera screen for every document and size: square, head about 60% of the height.
 * Tall formats like 35 × 45 mm need the head to fill ~72% of the photo; framing that tightly in the camera means
 * holding the phone close, which distorts the face. So the camera always leaves comfortable room, and the Adjust
 * step crops to the chosen size automatically (see autoFrame in Screens.kt).
 */
val CAPTURE_FRAMING get() = US_PASSPORT

/** Documents with their own rules (the dropdown) and plain standard sizes (the list below it). */
val DOCUMENTS = listOf(US_PASSPORT, INDIA_PASSPORT_ABROAD)
val STANDARD_SIZES = listOf(STANDARD_2X2, STANDARD_35X45, STANDARD_50X70)
val SPECS = DOCUMENTS + STANDARD_SIZES
