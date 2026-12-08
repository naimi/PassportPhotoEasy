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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import kotlin.math.min
import kotlin.math.roundToInt

enum class Step { CHOOSE, START, CAMERA, ADJUST, REVIEW, SAVE }

/** The whole app: Start → (Camera) → Adjust → Review → Save, with the guidelines screen on top of any step. */
@Composable
fun App() {
    val ctx = LocalContext.current
    // Chosen document, remembered between launches.
    val prefs = remember { ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    var spec by remember { mutableStateOf(SPECS.firstOrNull { it.name == prefs.getString("spec", null) } ?: SPECS.first()) }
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
            center()
            step = Step.ADJUST
        } catch (e: Exception) {
            Toast.makeText(ctx, "That photo couldn’t be opened. Choose a JPEG or PNG.", Toast.LENGTH_LONG).show()
        }
    }
    fun startOver() { bmp = null; result = null; head = null; checks = emptyList(); whiten = false; step = Step.START }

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
    }

    // Re-crop and re-check shortly after the user stops moving the photo.
    LaunchedEffect(b, zoom, off, frame, whiten, spec) {
        if (b != null && frame > 0) {
            delay(300)
            busy = true
            val (c, ok) = withContext(Dispatchers.Default) { finalCrop(b, off, s, frame, frameH, whiten) }
            segFailed = ok != null; vm.segMsg = ok; result = c
            val m = withContext(Dispatchers.Default) { measureHead(c) }
            head = m
            // Lighting checks look at the crop before any background change.
            val plain = if (!whiten) c else withContext(Dispatchers.Default) {
                capSize(cropFrame(b, off, s, frame, frameH))
            }
            checks = headChecks(m, spec) + poseChecks(m, spec) + photoChecks(spec, m, plain, fromCamera, takenAt) + withContext(Dispatchers.Default) { analyze(c, plain, m?.cheekDiff) }
            busy = false
        }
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
            spec, b, s, off, head, checks, busy,
            onFrame = { frame = it; if (needsCenter) center() },
            onGesture = { c, pan, z ->
                val fh = frameHNow()
                val base = coverScale(b, frame, fh)
                val nz = (zoom * z).coerceIn(1f, 4f); val r = nz / zoom
                val moved = Offset(c.x - (c.x - off.x) * r, c.y - (c.y - off.y) * r) + pan
                zoom = nz; off = clampOff(moved, base * nz, b, frame, fh)
            },
            onGuide = { guide = it }, onBack = { step = Step.START }, onNext = { step = Step.REVIEW },
            retakeLabel = if (fromCamera) "Retake" else "Choose another",
            onRetake = { if (fromCamera) takePhoto() else choosePhoto() },
        )
        Step.REVIEW -> ReviewScreen(
            spec, result, checks, busy, whiten, segFailed, vm.segMsg, ticked,
            // Things the app can't check itself for this photo.
            manual = spec.manualChecks +
                (if (!fromCamera && takenAt == null) listOf("Taken in the last 6 months") else emptyList()) +
                (if (!fromCamera) listOf("No filters, editing, or AI") else emptyList()),
            onWhiten = { whiten = it }, onGuide = { guide = it },
            onBack = { step = Step.ADJUST }, onNext = { step = Step.SAVE },
        )
        Step.SAVE -> SaveScreen(
            spec, result, busy, vm.fourUp, { vm.fourUp = it }, whiten && segFailed,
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

/** Top bar (back, title, step counter), a content area, and a bottom bar for the main action. */
@Composable
fun StepScaffold(
    title: String,
    stepLabel: String? = null,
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
            if (stepLabel != null) Text(
                stepLabel, style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 16.dp)
            )
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content
        )
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = bottom)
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
        "Take photo", onBack = onBack,
        bottom = {
            Button(onTake, Modifier.fillMaxWidth()) { Text("Take photo") }
            OutlinedButton(onChoose, Modifier.fillMaxWidth()) { Text("Choose from gallery") }
            TextButton(onGuide, Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Info, null); Spacer(Modifier.width(8.dp)); Text("Photo guidelines")
            }
        },
    ) {
        Text(
            if (spec in STANDARD_SIZES) "Standard size · ${spec.sizeText}" else "${spec.name} · ${spec.sizeText}",
            style = MaterialTheme.typography.titleMedium,
        )
        val tm = rememberTextMeasurer()
        val ink = MaterialTheme.colorScheme.onSurface
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.3f)) { drawExampleDiagram(tm, ink, spec) }
        Text(spec.summary, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

// ---- 1. Choose ----

/** First screen: a document (dropdown, with its own rules) or a plain standard size, then Next. */
@Composable
fun ChooseScreen(spec: PhotoSpec, onSelect: (PhotoSpec) -> Unit, onNext: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    StepScaffold(
        "Passport Photo",
        bottom = { Button(onNext, Modifier.fillMaxWidth()) { Text("Next") } },
    ) {
        Text("What is the photo for?", style = MaterialTheme.typography.titleMedium)
        // Document dropdown. Shows "Choose a document" while a standard size is selected instead.
        val doc = spec.takeIf { it in DOCUMENTS }
        Box {
            OutlinedCard(onClick = { open = true }, modifier = Modifier.fillMaxWidth(),
                border = androidx.compose.foundation.BorderStroke(if (doc != null) 2.dp else 1.dp,
                    if (doc != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(doc?.name ?: "Choose a document", style = MaterialTheme.typography.titleMedium)
                        if (doc != null) Text(doc.forWhat, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("▾", style = MaterialTheme.typography.titleMedium)
                }
            }
            DropdownMenu(open, { open = false }) {
                DOCUMENTS.forEach { d ->
                    DropdownMenuItem(text = { Text(d.name) }, onClick = { onSelect(d); open = false })
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Text("Or a standard size", style = MaterialTheme.typography.titleMedium)
        STANDARD_SIZES.forEach { sz ->
            Row(
                Modifier.fillMaxWidth().clickable { onSelect(sz) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = spec == sz, onClick = { onSelect(sz) })
                Column {
                    Text(sz.sizeText, style = MaterialTheme.typography.bodyLarge)
                    Text(sz.forWhat, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ---- 2. Adjust ----

@Composable
fun AdjustScreen(
    spec: PhotoSpec, b: Bitmap, s: Float, off: Offset, head: HeadMeasure?, checks: List<Check>, busy: Boolean,
    onFrame: (Float) -> Unit, onGesture: (Offset, Offset, Float) -> Unit,
    onGuide: (String) -> Unit, onBack: () -> Unit, onNext: () -> Unit,
    retakeLabel: String, onRetake: () -> Unit,
) {
    val ok = head != null && spec.headOk(head) && spec.eyesOk(head)
    StepScaffold(
        "Adjust", "2 of 4", onBack, scroll = false,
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
                .pointerInput(b) { detectTransformGestures { c, pan, z, _ -> onGesture(c, pan, z) } }
        ) {
            val ib = remember(b) { b.asImageBitmap() }
            Canvas(Modifier.fillMaxSize()) {
                drawImage(ib, dstOffset = IntOffset(off.x.roundToInt(), off.y.roundToInt()),
                    dstSize = IntSize((b.width * s).roundToInt(), (b.height * s).roundToInt()))
                drawFramingGuide(spec, ok)
            }
        }
        Text("Drag and pinch so your head fits the oval.", style = MaterialTheme.typography.bodyMedium)
        // Head-size status, tappable for the size guidelines.
        // Show the most serious of the head-size and eye-position results; one combined line once both pass.
        val pos = if (checks.isEmpty()) emptyList() else headChecks(head, spec)
        val headCheck = pos.firstOrNull { it.status == Status.FIX } ?: pos.firstOrNull { it.status == Status.CHECK }
            ?: pos.firstOrNull()?.let { Check(Status.PASS, "Size and position look good", section = Sections.SIZE) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                headCheck != null && !busy -> {
                    StatusIcon(headCheck.status); Spacer(Modifier.width(8.dp))
                    Text(headCheck.title, Modifier.weight(1f))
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
) {
    var showPassed by remember { mutableStateOf(false) }
    var showDisclaimer by remember { mutableStateOf(false) }
    StepScaffold(
        "Review", "3 of 4", onBack,
        bottom = { Button(onNext, Modifier.fillMaxWidth(), enabled = !busy && result != null) { Text("Next") } },
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth(0.7f).aspectRatio(spec.aspect).border(1.dp, MaterialTheme.colorScheme.outline)) {
                if (result != null) Image(remember(result) { result.asImageBitmap() }, "Your passport photo", Modifier.fillMaxSize())
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(whiten, onWhiten)
            Spacer(Modifier.width(12.dp))
            Text("White background", Modifier.weight(1f))
            InfoButton("About white background") { showDisclaimer = true }
        }
        if (segFailed && whiten) Text(segMsg ?: "Couldn’t replace the background, so the original is kept.", color = Status.FIX.color, style = MaterialTheme.typography.bodySmall)

        if (!busy && checks.isNotEmpty()) {
            val issues = checks.filter { it.status != Status.PASS }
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
    if (showDisclaimer) AlertDialog(
        onDismissRequest = { showDisclaimer = false },
        confirmButton = { TextButton({ showDisclaimer = false }) { Text("OK") } },
        title = { Text("White background") },
        text = { Text(spec.whiteBgNote) },
    )
}

// ---- 4. Save ----

@Composable
fun SaveScreen(
    spec: PhotoSpec, result: Bitmap?, busy: Boolean, fourUp: Boolean, onFourUp: (Boolean) -> Unit, bgFailed: Boolean,
    onGuide: (String) -> Unit, onBack: () -> Unit, onStartOver: () -> Unit,
    onSavedDigital: (Bitmap) -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(result, fourUp) {
        sheet = result?.let { r -> withContext(Dispatchers.Default) { renderPrintSheet(r, spec, fourUp) } }
    }
    val canSave = result != null && !busy && !bgFailed
    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    StepScaffold(
        "Save", "4 of 4", onBack,
        bottom = { OutlinedButton(onStartOver, Modifier.fillMaxWidth()) { Text("Start over") } },
    ) {
        if (bgFailed) Text("Background replacement failed. Turn it off on the Review step to save.", color = Status.FIX.color)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Digital photo", style = MaterialTheme.typography.titleMedium)
                Text(spec.digitalNote, style = MaterialTheme.typography.bodySmall)
                Button(enabled = canSave, onClick = {
                    val r = result ?: return@Button
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { savePhoto(ctx, r).also { if (it) onSavedDigital(r) } }
                        toast(if (ok) "Saved to Pictures/PassportPhoto" else "Couldn’t save the photo")
                    }
                }) { Text("Save photo") }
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
                Button(enabled = canSave && sheet != null, onClick = {
                    val sh = sheet ?: return@Button
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            saveJpeg(ctx, sh, "passport-photo-4x6-${if (spec.widthMm != spec.heightMm) copiesPerSheet(spec) else if (fourUp) 4 else 2}up-${System.currentTimeMillis()}.jpg")
                        }
                        toast(if (ok) "Saved 4×6 print to Pictures/PassportPhoto" else "Couldn’t save the print sheet")
                    }
                }) { Text("Save print") }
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
