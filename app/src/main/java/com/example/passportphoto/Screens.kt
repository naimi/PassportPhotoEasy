package com.example.passportphoto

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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

enum class Step { CHOOSE, START, CAMERA, ADJUST, REVIEW, SAVE }

/** The whole app: Start → (Camera) → Adjust → Review → Save, with the guidelines screen on top of any step. */
@Composable
fun App() {
    val ctx = LocalContext.current
    // Chosen document, remembered between launches.
    val prefs = remember { ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var spec by remember {
        // Earlier versions stored these older names.
        val saved = when (val n = prefs.getString("spec", null)) { "US passport" -> US_PASSPORT.name; "Indian passport (abroad)" -> INDIA_PASSPORT_ABROAD.name; else -> n }
        mutableStateOf(SPECS.firstOrNull { it.name == saved } ?: SPECS.first())
    }
    // Photo, crop, analysis and step all live in PhotoState, so they survive the activity being rebuilt.
    val vm: PhotoState = viewModel()
    var step by vm::step
    var guide by vm::guide
    var bmp by vm::bmp
    var zoom by vm::zoom
    var off by vm::off
    var frame by vm::frame
    var needsCenter by vm::needsCenter
    var whiten by vm::whiten
    var enhance by vm::enhance
    var result by vm::result
    var segFailed by vm::segFailed
    var head by vm::head
    var checks by vm::checks
    var busy by vm::busy
    var fromCamera by vm::fromCamera
    var takenAt by vm::takenAt
    val ticked = vm.ticked

    // The crop frame is `frame` wide (measured on screen) and frameH tall, in the chosen size's shape.
    // Read at the moment it's needed: callbacks like onFrame run before the next recomposition, so a value captured
    // earlier can be stale (it was 0 right after install, which pushed the photo half a frame up).
    fun frameHNow() = if (frame > 0f) frame / spec.aspect else 0f
    val frameH = frameHNow()
    fun center() {
        val b = bmp ?: return
        if (frame <= 0f) { needsCenter = true; return }
        val fh = frameHNow()
        val s = coverScale(b, frame, fh)
        zoom = 1f
        off = clampOff(Offset((frame - b.width * s) / 2, (fh - b.height * s) / 2), s, b, frame, fh)
        needsCenter = false
    }
    fun load(uri: Uri) {
        try {
            bmp = decode(ctx, uri)
            takenAt = if (fromCamera) null else photoDate(ctx, uri)
            result = null; head = null; checks = emptyList(); segFailed = false; ticked.clear()
            vm.framed = false; vm.autoNext = true; vm.saved.clear()
            center()
            step = Step.ADJUST
        } catch (e: Exception) {
            Toast.makeText(ctx, "That photo couldn’t be opened. Choose a JPEG or PNG.", Toast.LENGTH_LONG).show()
        }
    }
    fun startOver() { bmp = null; result = null; head = null; checks = emptyList(); whiten = false; enhance = false; step = Step.START }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) { fromCamera = false; load(u) } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) step = Step.CAMERA else Toast.makeText(ctx, "Camera permission is needed to take a photo.", Toast.LENGTH_LONG).show()
    }
    val takePhoto = {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) step = Step.CAMERA
        else perm.launch(Manifest.permission.CAMERA)
    }
    val choosePhoto = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    val b = bmp
    val s = if (b != null && frame > 0) coverScale(b, frame, frameH) * zoom else 1f

    // Automatic framing: find the head in the whole photo, then zoom and move so it has the chosen size's head size
    // and the chin sits on its chin line. Runs for each new photo and when the size changes. The user can still
    // drag and pinch afterwards. If the head is already too big for the size, it stays at the closest fit (zoom 1).
    var fullMeasure by remember { mutableStateOf<Pair<Bitmap, HeadMeasure?>?>(null) }
    LaunchedEffect(bmp, spec) {
        val img = bmp ?: return@LaunchedEffect
        center()
        val m = fullMeasure?.takeIf { it.first === img }?.second
            ?: withContext(Dispatchers.Default) { measureHead(img) }.also { fullMeasure = img to it }
        if (m == null) return@LaunchedEffect
        snapshotFlow { frame }.first { it > 0f }
        val fw = frame; val fh = frameHNow()
        val base = coverScale(img, fw, fh)
        val target = (spec.headMin + spec.headMax) / 2f * fh          // head height on screen we want
        val z = (target / (m.head * img.height) / base).coerceIn(1f, 4f)
        val sEff = base * z
        zoom = z
        off = clampOff(
            Offset(fw / 2f - m.centerX * img.width * sEff, spec.chin * fh - m.chin * img.height * sEff),
            sEff, img, fw, fh,
        )
        vm.framed = true
    }

    // Re-crop and re-check shortly after the user stops moving the photo.
    LaunchedEffect(b, zoom, off, frame, whiten, enhance, vm.enhanceLevel, spec) {
        if (b != null && frame > 0) {
            delay(300)
            busy = true
            val fc = withContext(Dispatchers.Default) { finalCrop(b, off, s, frame, frameH, whiten, if (enhance) vm.enhanceLevel else null, straighten = enhance) }
            val c = fc.bitmap
            segFailed = fc.segMsg != null; vm.segMsg = fc.segMsg; result = c
            // The effect also re-runs when the screen is rebuilt (rotation, theme change, coming back to the app);
            // only forget what was saved if the photo itself changed.
            val made = listOf(b, zoom, off, frame, whiten, enhance, vm.enhanceLevel, spec.name)
            if (made != vm.savedFrom) { vm.saved.clear(); vm.savedFrom = made }
            val m = withContext(Dispatchers.Default) { measureHead(c) }
            head = m
            // Lighting checks look at the crop before any background or light change.
            val plain = if (!whiten && !enhance && fc.turned == 0f) c else withContext(Dispatchers.Default) {
                capSize(cropFrame(b, off, s, frame, frameH))
            }
            // So does the cheek comparison: measured on the edited photo, brightening could hide side lighting.
            val cheeks = (if (plain === c) m else withContext(Dispatchers.Default) { measureHead(plain) })?.cheekDiff
            vm.original = if (plain === c) null else plain
            // Light correction that actually evened out side lighting (measured on the result) turns the original's
            // side-lighting warning into a note that the photo was edited. Otherwise the original's result stands.
            val evened0 = enhance && fc.shadowsLifted && (m?.cheekDiff ?: 1f) < 0.15f
            val base = headChecks(m, spec, zoom <= 1.01f, off.y >= -1f) + poseChecks(m, spec) + photoChecks(spec, m, plain, fromCamera, takenAt) + withContext(Dispatchers.Default) { analyze(c, plain, cheeks) }
            // Only counts if the original photo actually had a side-lighting warning to replace.
            val evened = evened0 && base.any { it.title.startsWith(SIDE_LIGHT) }
            val all = base +
                // Never call an edited photo simply "ready".
                // One note for the edit; it says so when the photo was also turned to level the eyes.
                (if (enhance && (!evened || fc.turned != 0f)) {
                    val deg = "%.0f".format(abs(fc.turned).coerceAtLeast(1f))
                    val title = when {
                        fc.turned == 0f -> "Photo was enhanced"
                        evened -> "Turned $deg° to level your eyes"
                        else -> "Photo was enhanced and turned $deg° to level your eyes"
                    }
                    listOf(Check(Status.CHECK, title, "Edited photos may be rejected. Turn off “Enhance photo” to be safe."))
                } else emptyList())
            checks = all.map { ch ->
                if (evened && ch.title.startsWith(SIDE_LIGHT)) Check(Status.CHECK, "Side lighting was evened out",
                    "The original photo had uneven light, and edited photos may be rejected. Retaking while facing a window is safest.")
                else ch
            }
            busy = false
        }
    }

    // A new photo whose automatic framing passes skips Adjust. Otherwise Adjust stays open for the user to fix it.
    LaunchedEffect(vm.autoNext, vm.framed, busy, head, step, guide) {
        if (vm.autoNext && vm.framed && !busy && step == Step.ADJUST && guide == null &&
            head != null && headChecks(head, spec).all { it.status == Status.PASS }
        ) { vm.autoNext = false; step = Step.REVIEW }
    }

    BackHandler(enabled = guide != null || step != Step.CHOOSE) {
        when {
            guide != null -> guide = null
            step == Step.START -> step = Step.CHOOSE
            step == Step.SAVE -> step = Step.REVIEW
            step == Step.REVIEW -> step = Step.ADJUST
            else -> step = Step.START
        }
    }

    guide?.let { section ->
        GuidelinesScreen(spec, section, onBack = { guide = null })
        return
    }
    if (b == null && step !in setOf(Step.CHOOSE, Step.START, Step.CAMERA)) step = Step.START

    when (step) {
        Step.CHOOSE -> ChooseScreen(
            spec, onSelect = { spec = it; prefs.edit().putString("spec", it.name).apply() },
            onNext = { step = Step.START },
        )
        Step.START -> StartScreen(
            spec, takePhoto, choosePhoto, onGuide = { guide = spec.guide.first().id },
            onBack = { step = Step.CHOOSE },
        )
        Step.CAMERA -> CameraScreen(onPhoto = { fromCamera = true; load(it) }, onClose = { step = Step.START }, onTips = { guide = Sections.SETUP }, spec = CAPTURE_FRAMING)
        Step.ADJUST -> if (b != null) AdjustScreen(
            spec, b, s, off, head, checks, busy, zoomedOut = zoom <= 1.01f,
            onFrame = { frame = it; if (needsCenter) center() },
            onGesture = { c, pan, z ->
                vm.autoNext = false          // the user has taken over the framing
                val fh = frameHNow()
                val base = coverScale(b, frame, fh)
                val nz = (zoom * z).coerceIn(1f, 4f); val r = nz / zoom
                val moved = Offset(c.x - (c.x - off.x) * r, c.y - (c.y - off.y) * r) + pan
                zoom = nz; off = clampOff(moved, base * nz, b, frame, fh)
            },
            onGuide = { guide = it }, onBack = { step = Step.START }, onNext = { vm.autoNext = false; step = Step.REVIEW },
            retakeLabel = if (fromCamera) "Retake" else "Choose another",
            onRetake = { if (fromCamera) takePhoto() else choosePhoto() },
        )
        Step.REVIEW -> ReviewScreen(
            spec, result, checks, busy, whiten, segFailed, vm.segMsg, ticked,
            // Things the app can't check itself for this photo.
            manual = spec.manualChecks +
                (if (!fromCamera && takenAt == null) listOf("Taken in the last 6 months") else emptyList()) +
                (if (!fromCamera) listOf("No filters, editing, or AI") else emptyList()),
            onWhiten = { whiten = it }, enhance = enhance, onEnhance = { enhance = it },
            level = vm.enhanceLevel, onLevel = { vm.enhanceLevel = it }, original = vm.original, onGuide = { guide = it },
            onBack = { step = Step.ADJUST }, onNext = { step = Step.SAVE },
            retakeLabel = if (fromCamera) "Retake" else "Choose another",
            onRetake = { if (fromCamera) takePhoto() else choosePhoto() },
        )
        Step.SAVE -> SaveScreen(
            spec, result, busy, vm.fourUp, { vm.fourUp = it }, whiten && segFailed, vm.saved,
            onGuide = { guide = it }, onBack = { step = Step.REVIEW }, onStartOver = { startOver() },
            // Debug builds only: keep the original, the plain crop and the result for background testing.
            onSavedDigital = { after ->
                val orig = bmp
                if (orig != null && isDebugBuild(ctx)) {
                    val before = capSize(cropFrame(orig, off, s, frame, frameH))
                    saveTestCopies(ctx, orig, before, after)
                }
            },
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
        Card(Modifier.fillMaxWidth()) {
            Canvas(Modifier.fillMaxWidth().padding(12.dp).aspectRatio(1.3f)) { drawExampleDiagram(tm, ink, spec) }
        }
        Text(spec.summary, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

// ---- 1. Choose ----

/**
 * First screen: documents with their own rules, as cards grouped by country, then plain standard sizes.
 * Everything is one radio group, so TalkBack reads e.g. "India, Passport & OCI card, selected".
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
                GroupHeader(country)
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
                    Text(sz.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(112.dp))
                    Text(sz.forWhat, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun GroupHeader(text: String) = Text(
    text.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary,
    modifier = Modifier.padding(top = 8.dp).semantics { heading(); contentDescription = text },
)

/** One document as a tappable card: radio, short name, what it covers, and the size. */
@Composable
private fun DocumentCard(d: PhotoSpec, selected: Boolean, country: String, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    OutlinedCard(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "$country, ${d.shortName.ifEmpty { d.name }}. ${d.forWhat}. ${d.sizeText}" },
        border = androidx.compose.foundation.BorderStroke(if (selected) 2.dp else 1.dp, if (selected) cs.primary else cs.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = if (selected) cs.primaryContainer else cs.surfaceContainerLowest),
    ) {
        Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.Top) {
            RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 12.dp))
            Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(d.shortName.ifEmpty { d.name }, style = MaterialTheme.typography.titleMedium)
                Text(d.forWhat, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                Text(d.sizeText, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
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
    ticked: MutableList<Int>, manual: List<String>, onWhiten: (Boolean) -> Unit, onGuide: (String) -> Unit, onBack: () -> Unit, onNext: () -> Unit,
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
                Modifier.fillMaxWidth().clickable { if (i in ticked) ticked.remove(i) else ticked.add(i) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(i in ticked, { if (it) ticked.add(i) else ticked.remove(i) })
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
    spec: PhotoSpec, result: Bitmap?, busy: Boolean, fourUp: Boolean, onFourUp: (Boolean) -> Unit, bgFailed: Boolean,
    saved: MutableMap<String, SavedImage>,
    onGuide: (String) -> Unit, onBack: () -> Unit, onStartOver: () -> Unit,
    onSavedDigital: (Bitmap) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<Bitmap?>(null) }
    var saving by remember { mutableStateOf(false) }
    val printKey = "print-$fourUp"
    LaunchedEffect(result, fourUp) {
        sheet = result?.let { r -> withContext(Dispatchers.Default) { renderPrintSheet(r, spec, fourUp) } }
    }
    val canSave = result != null && !busy && !bgFailed && !saving
    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    StepScaffold(
        "Save", 4, onBack,
        bottom = { OutlinedButton(onStartOver, Modifier.fillMaxWidth()) { Text("Start over") } },
    ) {
        if (bgFailed) Text("Background replacement failed. Turn it off on the Review step to save.", color = Status.FIX.color)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Digital photo", style = MaterialTheme.typography.titleMedium)
                Text("For uploading to an online form.", style = MaterialTheme.typography.bodySmall)
                spec.digital.forEach { ex ->
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            if (spec.digital.size > 1) Text(ex.label, style = MaterialTheme.typography.bodyLarge)
                            Text(ex.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (ex.label !in saved) FilledTonalButton(enabled = canSave, onClick = {
                            val r = result ?: return@FilledTonalButton
                            saving = true
                            scope.launch {
                                val f = withContext(Dispatchers.IO) { savePhoto(ctx, r, ex)?.also { onSavedDigital(r) } }
                                if (f != null) saved[ex.label] = SavedImage(f.second, "${f.first.width} × ${f.first.height} px, ${f.first.kb} KB")
                                else toast("Couldn’t save the photo")
                                saving = false
                            }
                        }, modifier = Modifier.semantics { contentDescription = "Save for ${ex.label}" }) { Text("Save") }
                    }
                    saved[ex.label]?.let { SavedRow(it) }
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
                val savedPrint = saved[printKey]
                if (savedPrint != null) SavedRow(savedPrint)
                else FilledTonalButton(enabled = canSave && sheet != null, onClick = {
                    val sh = sheet ?: return@FilledTonalButton
                    saving = true
                    scope.launch {
                        val uri = withContext(Dispatchers.IO) {
                            saveJpeg(ctx, sh, "passport-photo-4x6-${if (spec.widthMm != spec.heightMm) copiesPerSheet(spec) else if (fourUp) 4 else 2}up-${System.currentTimeMillis()}.jpg")
                        }
                        if (uri != null) saved[printKey] = SavedImage(uri, "4×6 print sheet")
                        else toast("Couldn’t save the print sheet")
                        saving = false
                    }
                }) { Text("Save print") }
            }
        }
    }
}

/** Shown in place of a Save button once the image is in the gallery: confirmation, then Open and Share. */
@Composable
private fun SavedRow(image: SavedImage) {
    val ctx = LocalContext.current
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
                TextButton({ openImage(ctx, image.uri) }) { Text("Open") }
                TextButton({ shareImage(ctx, image.uri) }) { Text("Share") }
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
                    Canvas(Modifier.fillMaxWidth().aspectRatio(1.3f)) { drawExampleDiagram(tm, ink, spec) }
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
