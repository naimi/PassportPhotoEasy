package com.example.passportphoto.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.passportphoto.R
import com.example.passportphoto.data.SavedImage
import com.example.passportphoto.data.openImage
import com.example.passportphoto.data.shareImage
import com.example.passportphoto.model.CAPTURE_FRAMING
import com.example.passportphoto.model.DOCUMENTS
import com.example.passportphoto.model.DigitalExport
import com.example.passportphoto.model.GuideCard
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.STANDARD_SIZES
import com.example.passportphoto.model.Sections
import com.example.passportphoto.processing.Check
import com.example.passportphoto.processing.EnhanceLevel
import com.example.passportphoto.processing.Status
import com.example.passportphoto.processing.copiesPerSheet
import com.example.passportphoto.processing.headChecks
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The whole app: Start → (Camera) → Adjust → Review → Save, with the guidelines screen on top of any step. */
@Composable
fun App() {
    val ctx = LocalContext.current
    // Photo, crop, analysis and step all live in the ViewModel, so they survive the activity being rebuilt.
    val vm: PhotoViewModel = viewModel()
    // A snapshot for drawing. Callbacks that need the value right now read vm.state.value instead.
    val state by vm.state.collectAsStateWithLifecycle()
    val spec = state.spec

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
    // Handles the oldest pending event, then marks it handled; the changed list runs this again for the next one.
    // Keyed on the whole list, so two equal events in a row are both handled.
    LaunchedEffect(state.events) {
        val event = state.events.firstOrNull() ?: return@LaunchedEffect
        when (event) {
            UiEvent.PhotoNotTaken -> toast("Couldn’t take the photo. Try again.")
            UiEvent.PhotoNotOpened -> toast("That photo couldn’t be opened. Choose a JPEG or PNG.")
            UiEvent.PhotoNotSaved -> toast("Couldn’t save the photo")
            UiEvent.PrintSheetNotSaved -> toast("Couldn’t save the print sheet")
            is UiEvent.OpenImage -> openImage(ctx, event.uri)
            is UiEvent.ShareImage -> shareImage(ctx, event.uri)
        }
        vm.onEventHandled(event)
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) vm.onPhotoPicked(u) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.onCameraOpened() else toast("Camera permission is needed to take a photo.")
    }
    val takePhoto = {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) vm.onCameraOpened()
        else perm.launch(Manifest.permission.CAMERA)
    }
    val choosePhoto = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    val retake = { if (vm.state.value.fromCamera) takePhoto() else choosePhoto() }

    BackHandler(enabled = state.guide != null || state.step != Step.CHOOSE) { vm.onBack() }

    state.guide?.let { section ->
        GuidelinesScreen(spec, section, onBack = vm::onGuideClosed)
        return
    }

    when (state.step) {
        Step.CHOOSE -> ChooseScreen(
            spec, onSelect = vm::onSpecSelected, onNext = { vm.onNext(Step.CHOOSE) },
        )
        Step.START -> StartScreen(
            spec, takePhoto, choosePhoto, onGuide = { vm.onGuideOpened(spec.guide.first().id) }, onBack = vm::onBack,
        )
        Step.CAMERA -> CameraScreen(
            onCaptured = vm::onPhotoCaptured, onCaptureFailed = vm::onCaptureFailed, opening = state.openingShot,
            onClose = vm::onBack, onTips = { vm.onGuideOpened(Sections.SETUP) },
            voice = state.voice, onVoice = vm::onVoiceChanged, auto = state.autoCapture, onAuto = vm::onAutoCaptureChanged, spec = CAPTURE_FRAMING,
        )
        Step.ADJUST -> state.source?.let { photo ->
            AdjustScreen(
                spec, photo, state.scale, state.crop.offset, state.head, state.checks, state.busy, zoomedOut = state.zoomedOut,
                onFrame = vm::onFrameMeasured, onGesture = vm::onGesture,
                onGuide = vm::onGuideOpened, onBack = vm::onBack, onNext = { vm.onNext(Step.ADJUST) },
                retakeLabel = state.retakeLabel, onRetake = retake,
            )
        }
        Step.REVIEW -> ReviewScreen(
            spec, state.result, state.checks, state.busy, state.edits.whiten, state.segFailed, state.segMsg,
            state.ticked, onTick = vm::onTickChanged, manual = state.manualChecks,
            onWhiten = vm::onWhitenChanged, enhance = state.edits.enhance, onEnhance = vm::onEnhanceChanged,
            level = state.edits.level, onLevel = vm::onEnhanceLevelChanged, original = state.original, onGuide = vm::onGuideOpened,
            onBack = vm::onBack, onNext = { vm.onNext(Step.REVIEW) },
            retakeLabel = state.retakeLabel, onRetake = retake,
        )
        Step.SAVE -> SaveScreen(
            spec, state.canSave, state.backgroundFailed, state.saved,
            sheet = state.printSheet?.image, fourUp = state.fourUp, onFourUp = vm::onFourUpChanged,
            onSaveDigital = vm::onSaveDigital, onSavePrint = vm::onSavePrintSheet, onOpen = vm::onOpenImage, onShare = vm::onShareImage,
            onGuide = vm::onGuideOpened, onBack = vm::onBack, onStartOver = vm::onStartOver,
        )
    }
}

// ---- Shared layout ----

/** The four steps shown in the progress bar. Start and Adjust are both part of "Photo". */
val STEP_NAMES = listOf("Choose", "Photo", "Review", "Save")

/** Top bar (back, title), a progress bar for `step` (1-based, null = none), a content area, and a bottom bar. */
@Composable
fun StepScaffold(
    title: String,
    step: Int? = null,
    onBack: (() -> Unit)? = null,
    scroll: Boolean = true,
    bottom: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            else Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        if (step != null) StepProgress(step)
        Column(
            Modifier.weight(1f).fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content
        )
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = bottom)
    }
}

/** Four segments with names underneath; done and current steps are filled. Read as "Step 2 of 4, Photo". */
@Composable
fun StepProgress(step: Int) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)
            .clearAndSetSemantics { contentDescription = "Step $step of ${STEP_NAMES.size}, ${STEP_NAMES[step - 1]}" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        STEP_NAMES.forEachIndexed { i, name ->
            val n = i + 1
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(if (n < step) cs.secondary else if (n == step) cs.primary else cs.surfaceVariant, CircleShape))
                Text(name, style = MaterialTheme.typography.labelSmall,
                    color = if (n == step) cs.primary else cs.onSurfaceVariant,
                    fontWeight = if (n == step) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@Composable
fun InfoButton(label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Outlined.Info, label, tint = MaterialTheme.colorScheme.primary) }
}

@Composable
fun StatusIcon(status: Status) {
    Icon(if (status == Status.PASS) Icons.Filled.CheckCircle else Icons.Filled.Warning, status.label, tint = status.color)
}

// ---- 1. Start ----

@Composable
fun StartScreen(spec: PhotoSpec, onTake: () -> Unit, onChoose: () -> Unit, onGuide: () -> Unit, onBack: () -> Unit) {
    StepScaffold(
        "Take photo", 2, onBack = onBack,
        bottom = {
            Button(onTake, Modifier.fillMaxWidth()) { Text("Take photo") }
            OutlinedButton(onChoose, Modifier.fillMaxWidth()) { Text("Choose from gallery") }
            TextButton(onGuide, Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Info, null); Spacer(Modifier.width(8.dp)); Text("Photo guidelines")
            }
        },
    ) {
        // Document on one line, size on the next, so neither wraps mid-way.
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (spec in STANDARD_SIZES) "Standard size" else spec.name, style = MaterialTheme.typography.titleMedium)
            Text(spec.sizeText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val tm = rememberTextMeasurer()
        val ink = MaterialTheme.colorScheme.onSurface
        val example = ImageBitmap.imageResource(R.drawable.example_photo)
        Card(Modifier.fillMaxWidth()) {
            Canvas(Modifier.fillMaxWidth().padding(12.dp).aspectRatio(1.3f)) { drawExampleDiagram(tm, ink, spec, example) }
        }
        Text(spec.summary, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

// ---- 1. Choose ----

/**
 * First screen: documents with their own rules, as cards grouped by country, then plain standard sizes.
 * Everything is one radio group, so TalkBack reads e.g. "India, Passport, selected".
 */
@Composable
fun ChooseScreen(spec: PhotoSpec, onSelect: (PhotoSpec) -> Unit, onNext: () -> Unit) {
    StepScaffold(
        "Passport Photo", 1,
        bottom = { Button(onNext, Modifier.fillMaxWidth()) { Text("Next") } },
    ) {
        Text("What is the photo for?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DOCUMENTS.groupBy { it.country }.forEach { (country, docs) ->
                GroupHeader(country, docs.first().flag)
                docs.forEach { d -> DocumentCard(d, d == spec, country) { onSelect(d) } }
            }
            GroupHeader("Other sizes")
            STANDARD_SIZES.forEach { sz ->
                val selected = spec == sz
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton) { onSelect(sz) }
                        .semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
                    Column {
                        Text(sz.shortName.ifEmpty { sz.name }, style = MaterialTheme.typography.bodyLarge)
                        Text(sz.forWhat, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(text: String, flag: String = "") = Row(
    Modifier.padding(top = 8.dp).clearAndSetSemantics { heading(); contentDescription = text },
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    if (flag.isNotEmpty()) Text(flag, style = MaterialTheme.typography.headlineMedium)
    Text(text.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
}

/** One document as a tappable card: radio, short name, what it covers, its key rules, and a passport icon. */
@Composable
private fun DocumentCard(d: PhotoSpec, selected: Boolean, country: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    OutlinedCard(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "$country, ${d.shortName.ifEmpty { d.name }}. ${d.forWhat}. ${d.keyRules}" },
        border = androidx.compose.foundation.BorderStroke(if (selected) 2.dp else 1.dp, if (selected) cs.primary else cs.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = if (selected) cs.primaryContainer else cs.surfaceContainerLowest),
    ) {
        Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.Top) {
            RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
            Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(d.shortName.ifEmpty { d.name }, style = MaterialTheme.typography.titleMedium)
                Text(d.forWhat, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                Text(d.keyRules, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Box(
                Modifier.padding(end = 14.dp).size(44.dp).background(if (selected) cs.primary else cs.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(R.drawable.ic_passport), null, tint = if (selected) cs.onPrimary else cs.onSecondaryContainer) }
        }
    }
}

// ---- 2. Adjust ----

@Composable
fun AdjustScreen(
    spec: PhotoSpec, b: Bitmap, s: Float, off: Offset, head: HeadMeasure?, checks: List<Check>, busy: Boolean, zoomedOut: Boolean,
    onFrame: (Float) -> Unit, onGesture: (Offset, Offset, Float) -> Unit,
    onGuide: (String) -> Unit, onBack: () -> Unit, onNext: () -> Unit,
    retakeLabel: String, onRetake: () -> Unit,
) {
    val ok = head != null && spec.headOk(head) && spec.eyesOk(head)
    // Pinching out when the photo can't get any smaller does nothing, so say so right away.
    val zoomedNow = rememberUpdatedState(zoomedOut)
    var pinchedAtMin by remember { mutableStateOf(0L) }
    var showMin by remember { mutableStateOf(false) }
    LaunchedEffect(pinchedAtMin) { if (pinchedAtMin > 0) { showMin = true; delay(2500); showMin = false } }
    StepScaffold(
        "Adjust", 2, onBack, scroll = false,
        bottom = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onRetake, Modifier.weight(1f)) { Text(retakeLabel, maxLines = 1) }
                Button(onNext, Modifier.weight(2f)) { Text("Next") }
            }
        },
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(spec.aspect)
                .onSizeChanged { onFrame(it.width.toFloat()) }
                .border(2.dp, MaterialTheme.colorScheme.primary).clipToBounds()
                .pointerInput(b) {
                    detectTransformGestures { c, pan, z, _ ->
                        if (z < 0.99f && zoomedNow.value) pinchedAtMin = System.currentTimeMillis()
                        onGesture(c, pan, z)
                    }
                }
        ) {
            val ib = remember(b) { b.asImageBitmap() }
            Canvas(Modifier.fillMaxSize()) {
                drawImage(ib, dstOffset = IntOffset(off.x.roundToInt(), off.y.roundToInt()),
                    dstSize = IntSize((b.width * s).roundToInt(), (b.height * s).roundToInt()))
                drawFramingGuide(spec, ok)
            }
        }
        if (showMin) Text("The photo is already zoomed out all the way.", style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        else Text("Drag and pinch so your head fits the oval.", style = MaterialTheme.typography.bodyMedium)
        // Head-size status, tappable for the size guidelines.
        // Show the most serious of the head-size and eye-position results; one combined line once both pass.
        val pos = if (checks.isEmpty()) emptyList() else headChecks(head, spec, zoomedOut, off.y >= -1f)
        val headCheck = pos.firstOrNull { it.status == Status.FIX } ?: pos.firstOrNull { it.status == Status.CHECK }
            ?: pos.firstOrNull()?.let { Check(Status.PASS, "Size and position look good", section = Sections.SIZE) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                headCheck != null && !busy -> {
                    StatusIcon(headCheck.status); Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(headCheck.title)
                        if (headCheck.status != Status.PASS && headCheck.detail.isNotEmpty())
                            Text(headCheck.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                else -> { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Measuring…", Modifier.weight(1f)) }
            }
            InfoButton("Size guidelines") { onGuide(Sections.SIZE) }
        }
    }
}

// ---- 3. Review ----

@Composable
fun ReviewScreen(
    spec: PhotoSpec, result: Bitmap?, checks: List<Check>, busy: Boolean, whiten: Boolean, segFailed: Boolean, segMsg: String?,
    ticked: Set<Int>, onTick: (Int, Boolean) -> Unit, manual: List<String>, onWhiten: (Boolean) -> Unit, onGuide: (String) -> Unit, onBack: () -> Unit, onNext: () -> Unit,
    retakeLabel: String, onRetake: () -> Unit, enhance: Boolean, onEnhance: (Boolean) -> Unit,
    level: EnhanceLevel, onLevel: (EnhanceLevel) -> Unit, original: Bitmap?,
) {
    var showPassed by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<String, String>?>(null) }   // open ⓘ dialog: title and text
    StepScaffold(
        "Review", 3, onBack,
        bottom = { Button(onNext, Modifier.fillMaxWidth(), enabled = !busy && result != null) { Text("Next") } },
    ) {
        Verdict(checks, busy, manual.size - ticked.count { it < manual.size })

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth(0.7f).aspectRatio(spec.aspect).border(1.dp, MaterialTheme.colorScheme.outline)) {
                // Press and hold to see the photo before any edits.
                var showOriginal by remember { mutableStateOf(false) }
                val shown = if (showOriginal && original != null) original else result
                val holdable = Modifier.fillMaxSize().then(if (original == null) Modifier else Modifier
                    .pointerInput(original) { detectTapGestures(onPress = { showOriginal = true; tryAwaitRelease(); showOriginal = false }) }
                    .semantics {
                        customActions = listOf(CustomAccessibilityAction(if (showOriginal) "Show edited photo" else "Show original photo") {
                            showOriginal = !showOriginal; true
                        })
                    })
                if (shown != null) Image(remember(shown) { shown.asImageBitmap() },
                    if (showOriginal) "Your photo before edits" else "Your passport photo", holdable)
                if (showOriginal && original != null) Text("Original", Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(Color(0xCC111A23), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
        }
        if (original != null) Text("Press and hold the photo to see the original.", Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            FilledTonalButton(onBack) { Text("Adjust") }
            FilledTonalButton(onRetake) { Text(retakeLabel) }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
                Text("Optional edits", style = MaterialTheme.typography.titleSmall)
                Text("Offices may reject edited photos.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                EditSwitch("White background", whiten, onWhiten) { note = "White background" to spec.whiteBgNote }
                EditSwitch("Enhance photo", enhance, onEnhance) { note = "Enhance photo" to ENHANCE_NOTE }
                if (enhance) Row(
                    Modifier.padding(start = 64.dp, bottom = 8.dp).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    EnhanceLevel.entries.forEach { lv ->
                        FilterChip(lv == level, { onLevel(lv) }, { Text(lv.label) },
                            modifier = Modifier.semantics { contentDescription = "${lv.label} strength" })
                    }
                }
            }
        }
        if (segFailed && whiten) Text(segMsg ?: "Couldn’t replace the background, so the original is kept.", color = Status.FIX.color, style = MaterialTheme.typography.bodySmall)

        if (!busy && checks.isNotEmpty()) {
            // Things to fix first, then things to check.
            val issues = checks.filter { it.status == Status.FIX } + checks.filter { it.status == Status.CHECK }
            val passed = checks.filter { it.status == Status.PASS }
            issues.forEach { c ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 12.dp)) { StatusIcon(c.status) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).padding(top = 12.dp)) {
                        Text(c.title, fontWeight = FontWeight.Medium)
                        if (c.detail.isNotEmpty()) Text(c.detail, style = MaterialTheme.typography.bodySmall)
                    }
                    if (c.section.isNotEmpty()) InfoButton("How to fix") { onGuide(c.section) }
                }
            }
            if (passed.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().clickable { showPassed = !showPassed }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusIcon(Status.PASS); Spacer(Modifier.width(12.dp))
                    Text("${passed.size} checks passed", Modifier.weight(1f))
                    Text(if (showPassed) "Hide" else "Show", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
                if (showPassed) passed.forEach { c ->
                    Text("✓  ${c.title}", Modifier.padding(start = 36.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("Automatic checks are estimates.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        HorizontalDivider()
        Text("Check these yourself", style = MaterialTheme.typography.titleSmall)
        manual.forEachIndexed { i, item ->
            Row(
                Modifier.fillMaxWidth().clickable { onTick(i, i !in ticked) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(i in ticked, { onTick(i, it) })
                Text(item, style = MaterialTheme.typography.bodyMedium)
            }
        }
        TextButton({ onGuide(spec.guide.first().id) }) { Text("See all guidelines") }
    }
    note?.let { (title, text) ->
        AlertDialog(
            onDismissRequest = { note = null },
            confirmButton = { TextButton({ note = null }) { Text("OK") } },
            title = { Text(title) },
            text = { Text(text) },
        )
    }
}

private const val ENHANCE_NOTE = "Corrects brightness and color, lightens shadows on the face, tones down shine, " +
    "reduces camera grain and sharpens slightly. If your head is a little tilted, it turns the photo (up to 15°) so your eyes are level. " +
    "It doesn’t smooth skin or change your features. " +
    "Many offices, including the US State Department, reject photos changed with software. Retaking the photo in better light is the safest choice."

@Composable
private fun EditSwitch(label: String, on: Boolean, onChange: (Boolean) -> Unit, onInfo: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).toggleable(on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
            Switch(on, null)
            Spacer(Modifier.width(12.dp))
            Text(label)
        }
        InfoButton("About: $label", onInfo)
    }
}

/**
 * One-line answer to "can I use this photo?", from the automatic checks: things to fix, things to check, or ready.
 * `manualLeft` is how many "Check these yourself" items aren't ticked yet.
 */
@Composable
private fun Verdict(checks: List<Check>, busy: Boolean, manualLeft: Int) {
    val fix = checks.count { it.status == Status.FIX }
    val check = checks.count { it.status == Status.CHECK }
    fun things(n: Int) = if (n == 1) "1 thing" else "$n things"
    val yourself = if (manualLeft > 0) " Also tick ${if (manualLeft == 1) "the item" else "the $manualLeft items"} at the bottom yourself." else ""
    val (status, title, detail) = when {
        busy || checks.isEmpty() -> Triple(null, "Checking your photo…", "")
        fix > 0 -> Triple(Status.FIX, "${things(fix)} to fix", "Fix ${if (fix == 1) "it" else "these"} before you use the photo, or it may be rejected.")
        check > 0 -> Triple(Status.CHECK, "Almost ready: ${things(check)} to check", "See below.$yourself")
        else -> Triple(Status.PASS, "Ready to use", "All automatic checks passed.$yourself")
    }
    val tint = status?.color ?: MaterialTheme.colorScheme.outline
    Card(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = tint.copy(alpha = 0.12f)),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (status == null) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            else Icon(if (status == Status.PASS) Icons.Filled.CheckCircle else Icons.Filled.Warning, null, tint = tint, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---- 4. Save ----

@Composable
fun SaveScreen(
    spec: PhotoSpec, canSave: Boolean, bgFailed: Boolean, saved: Map<String, SavedImage>,
    sheet: Bitmap?, fourUp: Boolean, onFourUp: (Boolean) -> Unit,
    onSaveDigital: (DigitalExport) -> Unit, onSavePrint: () -> Unit, onOpen: (Uri) -> Unit, onShare: (Uri) -> Unit,
    onGuide: (String) -> Unit, onBack: () -> Unit, onStartOver: () -> Unit,
) {
    StepScaffold(
        "Save", 4, onBack,
        bottom = { OutlinedButton(onStartOver, Modifier.fillMaxWidth()) { Text("Start over") } },
    ) {
        if (bgFailed) Text("Background replacement failed. Turn it off on the Review step to save.", color = Status.FIX.color)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Digital photo", style = MaterialTheme.typography.titleMedium)
                Text("Saves to your gallery, so you can add it to an online form yourself.", style = MaterialTheme.typography.bodySmall)
                spec.digital.forEach { ex ->
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            if (spec.digital.size > 1) Text(ex.label, style = MaterialTheme.typography.bodyLarge)
                            Text(ex.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (ex.label !in saved) FilledTonalButton(enabled = canSave, onClick = { onSaveDigital(ex) }, modifier = Modifier.semantics { contentDescription = "Save for ${ex.label}" }) { Text("Save") }
                    }
                    saved[ex.label]?.let { SavedRow(it, onOpen, onShare) }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("4×6 print", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    InfoButton("Printing tips") { onGuide(Sections.PRINTING) }
                }
                Text("Order it as a regular 4×6 photo, then cut along the marks.", style = MaterialTheme.typography.bodySmall)
                if (spec.widthMm == spec.heightMm) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Photos per sheet", style = MaterialTheme.typography.bodyMedium)
                    FilterChip(!fourUp, { onFourUp(false) }, { Text("2") })
                    FilterChip(fourUp, { onFourUp(true) }, { Text("4") })
                } else Text("${copiesPerSheet(spec)} photos per sheet", style = MaterialTheme.typography.bodyMedium)
                sheet?.let { sh ->
                    Image(remember(sh) { sh.asImageBitmap() }, "4×6 print sheet",
                        Modifier.fillMaxWidth().aspectRatio(1.5f).border(1.dp, MaterialTheme.colorScheme.outline))
                }
                if (fourUp && spec.widthMm == spec.heightMm) Text("The shop may trim about 1 mm off the outer edges.", style = MaterialTheme.typography.bodySmall)
                val savedPrint = saved[printKey(fourUp)]
                if (savedPrint != null) SavedRow(savedPrint, onOpen, onShare)
                else FilledTonalButton(enabled = canSave && sheet != null, onClick = onSavePrint) { Text("Save print") }
            }
        }
    }
}

/** Shown in place of a Save button once the image is in the gallery: confirmation, then Open and Share. */
@Composable
private fun SavedRow(image: SavedImage, onOpen: (Uri) -> Unit, onShare: (Uri) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)) {
            Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Saved to your gallery", style = MaterialTheme.typography.titleSmall)
                    Text("${image.info} · Pictures/PassportPhoto", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(Modifier.align(Alignment.End)) {
                TextButton({ onOpen(image.uri) }) { Text("Open") }
                TextButton({ onShare(image.uri) }) { Text("Share") }
            }
        }
    }
}

// ---- Guidelines ----

/** Full guidelines, opened scrolled to `sectionId`. */
@Composable
fun GuidelinesScreen(spec: PhotoSpec, sectionId: String, onBack: () -> Unit) {
    val state = rememberLazyListState()
    // Index of each section's header in the list: header, (diagram), card rows, notes.
    val starts = remember(spec) {
        var i = 0
        spec.guide.associate { sec ->
            val start = i
            i += 1 + (if (sec.showDiagram) 1 else 0) + (sec.cards.size + 1) / 2 + sec.notes.size
            sec.id to start
        }
    }
    LaunchedEffect(sectionId) { starts[sectionId]?.let { state.scrollToItem(it) } }
    val tm = rememberTextMeasurer()
    val ink = MaterialTheme.colorScheme.onSurface
    val example = ImageBitmap.imageResource(R.drawable.example_photo)
    val speaker = rememberSpeaker()

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column {
                Text("Photo guidelines", style = MaterialTheme.typography.titleLarge)
                Text(spec.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LazyColumn(state = state, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            spec.guide.forEach { sec ->
                item {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(sec.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
                        val on = speaker.speaking == sec.id   // resets by itself when reading finishes
                        TextButton(
                            onClick = {
                                if (on) speaker.stop() else speaker.say(spokenSection(sec, spec), sec.id)
                            },
                            modifier = Modifier.semantics { contentDescription = if (on) "Stop reading ${sec.title}" else "Read ${sec.title} aloud" },
                        ) { Text(if (on) "■ Stop" else "▶ Listen") }
                    }
                }
                if (sec.showDiagram) item {
                    Canvas(Modifier.fillMaxWidth().aspectRatio(1.3f)) { drawExampleDiagram(tm, ink, spec, example) }
                }
                sec.cards.chunked(2).forEach { row ->
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEach { GuideCardView(spec, it, Modifier.weight(1f)) }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
                sec.notes.forEach { note ->
                    item {
                        Row {
                            Text("•  ", style = MaterialTheme.typography.bodyMedium)
                            Text(note, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GuideCardView(spec: PhotoSpec, card: GuideCard, modifier: Modifier = Modifier) {
    val color = if (card.good) Status.PASS.color else Status.FIX.color
    Card(modifier.clearAndSetSemantics { contentDescription = (if (card.good) "Do: " else "Don't: ") + card.title }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium)) {
            Canvas(Modifier.fillMaxSize()) { drawExamplePerson(spec, card.look) }
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).background(color, CircleShape),
                contentAlignment = Alignment.Center
            ) { Text(if (card.good) "✓" else "✕", color = Color.White, fontWeight = FontWeight.Bold) }
        }
        Text(card.title, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
    }
}
