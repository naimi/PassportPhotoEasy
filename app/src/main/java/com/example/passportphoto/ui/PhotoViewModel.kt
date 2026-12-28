package com.example.passportphoto.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.passportphoto.data.ImageRepository
import com.example.passportphoto.data.SavedImage
import com.example.passportphoto.data.SettingsRepository
import com.example.passportphoto.di.DefaultDispatcher
import com.example.passportphoto.model.DigitalExport
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.processing.Check
import com.example.passportphoto.processing.CropInput
import com.example.passportphoto.processing.EnhanceLevel
import com.example.passportphoto.processing.PhotoProcessor
import com.example.passportphoto.processing.SIDE_LIGHT
import com.example.passportphoto.processing.Status
import com.example.passportphoto.processing.clampOff
import com.example.passportphoto.processing.copiesPerSheet
import com.example.passportphoto.processing.coverScale
import com.example.passportphoto.processing.headChecks
import com.example.passportphoto.processing.photoChecks
import com.example.passportphoto.processing.poseChecks
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something the UI does once, rather than state it shows. Waits in [PhotoUiState.events] until the UI has done it. */
sealed interface UiEvent {
    data object PhotoNotTaken : UiEvent
    data object PhotoNotOpened : UiEvent
    data object PhotoNotSaved : UiEvent
    data object PrintSheetNotSaved : UiEvent
    data class OpenImage(val uri: Uri) : UiEvent
    data class ShareImage(val uri: Uri) : UiEvent
}

/**
 * Owns the state of the photo in progress. The UI reads `state` and reports what happened through the on… functions.
 * Survives the activity being rebuilt (dark-mode switch, font size or language change, folding a foldable).
 */
@HiltViewModel
class PhotoViewModel @Inject constructor(
    private val images: ImageRepository,
    private val settings: SettingsRepository,
    private val processor: PhotoProcessor,
    @DefaultDispatcher private val dispatcher: CoroutineDispatcher,   // where the image processing runs
) : ViewModel() {
    private val _state = MutableStateFlow(
        PhotoUiState(spec = settings.loadSpec(), voice = settings.voice, autoCapture = settings.autoCapture)
    )
    val state: StateFlow<PhotoUiState> = _state.asStateFlow()

    /** Head measurement of the whole photo, kept so changing the size doesn't measure it again. */
    private var fullMeasure: Pair<Bitmap, HeadMeasure?>? = null
    private var opening: Job? = null

    init {
        // Both restart from scratch, cancelling work in progress, as soon as their inputs change.
        viewModelScope.launch {
            state.map { it.source to it.spec }.distinctUntilChanged().collectLatest { (photo, _) -> if (photo != null) autoFrame(photo) }
        }
        viewModelScope.launch {
            state.map { it.cropInput }.distinctUntilChanged().collectLatest { input ->
                if (input != null) {
                    delay(300)          // wait until the user stops moving the photo
                    cropAndCheck(input)
                }
            }
        }
        // The print sheet is only made, and kept, while the Save step is showing.
        viewModelScope.launch {
            state.map { if (it.step == Step.SAVE && it.result != null) Triple(it.result, it.spec, it.fourUp) else null }
                .distinctUntilChanged().collectLatest { wanted ->
                    val sheet = wanted?.let { (photo, spec, fourUp) ->
                        PrintSheet(withContext(dispatcher) { processor.renderPrintSheet(photo, spec, fourUp) }, fourUp)
                    }
                    _state.update { it.copy(printSheet = sheet) }
                }
        }
    }

    // ---- Navigation ----

    /** The chosen document or size is remembered between launches. */
    fun onSpecSelected(spec: PhotoSpec) {
        _state.update { it.copy(spec = spec) }
        settings.saveSpec(spec)
    }

    /**
     * Next was pressed on step `from`. Ignored if the app has already moved on, so a tap that lands just as Adjust
     * advances by itself can't skip Review.
     */
    fun onNext(from: Step) = _state.update {
        if (it.step != from) it else when (from) {
            Step.CHOOSE -> it.copy(step = Step.START)
            Step.ADJUST -> it.copy(step = Step.REVIEW, framing = it.framing.copy(autoNext = false))
            Step.REVIEW -> it.copy(step = Step.SAVE)
            else -> it
        }
    }

    fun onBack() = _state.update {
        when {
            it.guide != null -> it.copy(guide = null).advancedIfFramed()
            it.step == Step.CHOOSE || it.step == Step.START -> it.copy(step = Step.CHOOSE)
            it.step == Step.SAVE -> it.copy(step = Step.REVIEW)
            it.step == Step.REVIEW -> it.copy(step = Step.ADJUST)
            else -> it.copy(step = Step.START)
        }
    }

    fun onCameraOpened() {
        opening?.cancel()          // an earlier photo still being opened mustn't close the camera
        _state.update { it.copy(step = Step.CAMERA, openingShot = false) }
    }
    fun onGuideOpened(section: String) = _state.update { it.copy(guide = section) }
    fun onGuideClosed() = _state.update { it.copy(guide = null).advancedIfFramed() }

    /** Back to Start without a photo. The enhance strength and photos per sheet are kept. */
    fun onStartOver() = _state.update {
        it.copy(
            source = null, result = null, head = null, checks = emptyList(),
            edits = it.edits.copy(whiten = false, enhance = false), step = Step.START,
        )
    }

    // ---- Photo and framing ----

    /** A photo was chosen from the gallery. */
    fun onPhotoPicked(uri: Uri) = open(fromCamera = false) { uri }

    /** The camera took a photo: its JPEG bytes, and how many degrees to turn it to be upright. */
    fun onPhotoCaptured(jpeg: ByteArray, rotation: Int) {
        if (state.value.step == Step.CAMERA) open(fromCamera = true) { images.saveShot(jpeg, rotation) }
    }

    fun onCaptureFailed() = send(UiEvent.PhotoNotTaken)

    /**
     * Open the photo from `find` (null if it couldn't be saved) in the background, then forget the previous one's
     * results and go to Adjust. Dropped if the user goes to another step, or picks another photo, before it's open.
     */
    private fun open(fromCamera: Boolean, find: suspend () -> Uri?) {
        val pickedOn = state.value.step
        opening?.cancel()
        _state.update { it.copy(openingShot = fromCamera) }
        opening = viewModelScope.launch {
            try {
                val uri = find()
                if (uri == null) {
                    _state.update { it.copy(openingShot = false) }
                    send(UiEvent.PhotoNotTaken)
                    return@launch
                }
                val photo = images.decode(uri)
                val takenAt = if (fromCamera) null else images.photoDate(uri)
                _state.update {
                    if (it.step != pickedOn) it.copy(openingShot = false) else it.copy(
                        openingShot = false,
                        source = photo, fromCamera = fromCamera, takenAt = takenAt,
                        result = null, head = null, checks = emptyList(), segFailed = false, ticked = emptySet(), saved = emptyMap(),
                        framing = it.framing.copy(framed = false, autoNext = true),
                        step = Step.ADJUST,
                    ).centered()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(openingShot = false) }
                send(UiEvent.PhotoNotOpened)
            }
        }
    }

    fun onFrameMeasured(width: Float) = _state.update {
        val measured = it.copy(crop = it.crop.copy(frameWidth = width))
        val old = it.crop.frameWidth
        // The offset is in screen pixels, so it means nothing in a frame of another width (e.g. after unfolding the phone).
        if (it.framing.needsCenter || (old > 0f && old != width)) measured.centered() else measured
    }

    /** The user dragged or pinched the photo; `centroid` and `pan` are in screen pixels. */
    fun onGesture(centroid: Offset, pan: Offset, zoom: Float) = _state.update {
        val input = it.cropInput ?: return@update it
        val old = input.crop
        val fw = old.frameWidth; val fh = input.frameHeight
        val nz = (old.zoom * zoom).coerceIn(1f, 4f); val r = nz / old.zoom
        val moved = Offset(centroid.x - (centroid.x - old.offset.x) * r, centroid.y - (centroid.y - old.offset.y) * r) + pan
        it.copy(
            crop = old.copy(zoom = nz, offset = clampOff(moved, coverScale(input.source, fw, fh) * nz, input.source, fw, fh)),
            framing = it.framing.copy(autoNext = false),          // the user has taken over the framing
        )
    }

    /** Photo centered at its smallest size, or a note to do so once the frame has been measured. */
    private fun PhotoUiState.centered(): PhotoUiState {
        val b = source ?: return this
        val fw = crop.frameWidth
        if (fw <= 0f) return copy(framing = framing.copy(needsCenter = true))
        val fh = fw / spec.aspect
        val s = coverScale(b, fw, fh)
        return copy(
            crop = crop.copy(zoom = 1f, offset = clampOff(Offset((fw - b.width * s) / 2, (fh - b.height * s) / 2), s, b, fw, fh)),
            framing = framing.copy(needsCenter = false),
        )
    }

    // ---- Review and Save choices ----

    fun onWhitenChanged(on: Boolean) = _state.update { it.copy(edits = it.edits.copy(whiten = on)) }
    fun onEnhanceChanged(on: Boolean) = _state.update { it.copy(edits = it.edits.copy(enhance = on)) }
    fun onEnhanceLevelChanged(level: EnhanceLevel) = _state.update { it.copy(edits = it.edits.copy(level = level)) }
    fun onTickChanged(item: Int, on: Boolean) = _state.update { it.copy(ticked = if (on) it.ticked + item else it.ticked - item) }
    fun onFourUpChanged(on: Boolean) = _state.update { it.copy(fourUp = on) }

    fun onSaveDigital(export: DigitalExport) {
        val s = state.value
        val photo = s.result ?: return
        save(export.label, UiEvent.PhotoNotSaved) {
            images.savePhoto(photo, export)?.also {
                // Debug builds only: keep the original, the plain crop and the result for background testing.
                s.cropInput?.let { made -> images.saveTestCopies(made.source, photo) { processor.plainCrop(made) } }
            }
        }
    }

    fun onSavePrintSheet() {
        val s = state.value
        val sheet = s.printSheet ?: return
        val copies = if (s.spec.widthMm != s.spec.heightMm) copiesPerSheet(s.spec) else if (sheet.fourUp) 4 else 2
        save(printKey(sheet.fourUp), UiEvent.PrintSheetNotSaved) { images.savePrintSheet(sheet.image, copies) }
    }

    /** One save at a time. It finishes even if the user leaves the Save step. */
    private fun save(key: String, failed: UiEvent, write: suspend () -> SavedImage?) {
        if (!state.value.canSave) return
        val madeFrom = state.value.savedFrom
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            val image = write()
            _state.update {
                // Don't mark it as saved if the photo has been changed or replaced meanwhile.
                val current = it.source != null && it.source === madeFrom?.source && it.savedFrom == madeFrom
                it.copy(saving = false, saved = if (image != null && current) it.saved + (key to image) else it.saved)
            }
            if (image == null) send(failed)
        }
    }

    fun onOpenImage(uri: Uri) = send(UiEvent.OpenImage(uri))
    fun onShareImage(uri: Uri) = send(UiEvent.ShareImage(uri))

    // ---- One-off events ----

    /** Kept in the state, so an event isn't lost if the screen is being rebuilt or is in the background. */
    private fun send(event: UiEvent) = _state.update { it.copy(events = it.events + event) }

    /** The UI calls this once it has shown or done [event], so it isn't done again. */
    fun onEventHandled(event: UiEvent) = _state.update { it.copy(events = it.events - event) }

    // ---- Camera settings ----

    fun onVoiceChanged(on: Boolean) {
        _state.update { it.copy(voice = on) }
        settings.voice = on
    }

    fun onAutoCaptureChanged(on: Boolean) {
        _state.update { it.copy(autoCapture = on) }
        settings.autoCapture = on
    }

    // ---- Pipeline: automatic framing, then crop and checks ----

    /**
     * Find the head in the whole photo, then zoom and move so it has the chosen size's head size and the chin sits on
     * its chin line. Runs for each new photo and when the size changes, and again if the frame's width changes. The
     * user can still drag and pinch afterwards. If the head is already too big for the size, it stays at the closest
     * fit (zoom 1).
     */
    private suspend fun autoFrame(photo: Bitmap) {
        _state.update { it.centered() }
        val m = fullMeasure?.takeIf { it.first === photo }?.second
            ?: withContext(dispatcher) { processor.measureHead(photo) }.also { fullMeasure = photo to it }
        if (m == null) return
        state.map { it.crop.frameWidth }.filter { it > 0f }.distinctUntilChanged().collect {
            _state.update { it.framedOn(m).advancedIfFramed() }
        }
    }

    private fun PhotoUiState.framedOn(m: HeadMeasure): PhotoUiState {
        val input = cropInput ?: return this
        val img = input.source
        val fw = input.crop.frameWidth; val fh = input.frameHeight
        val base = coverScale(img, fw, fh)
        val target = (spec.headMin + spec.headMax) / 2f * fh          // head height on screen we want
        val z = (target / (m.head * img.height) / base).coerceIn(1f, 4f)
        val sEff = base * z
        return copy(
            crop = crop.copy(zoom = z, offset = clampOff(
                Offset(fw / 2f - m.centerX * img.width * sEff, spec.chin * fh - m.chin * img.height * sEff),
                sEff, img, fw, fh,
            )),
            framing = framing.copy(framed = true),
        )
    }

    /** A new photo whose automatic framing passes skips Adjust. Otherwise Adjust stays open for the user to fix it. */
    private fun PhotoUiState.advancedIfFramed() =
        if (framing.autoNext && framing.framed && !busy && step == Step.ADJUST && guide == null &&
            head != null && headChecks(head, spec).all { it.status == Status.PASS }
        ) copy(framing = framing.copy(autoNext = false), step = Step.REVIEW) else this

    private suspend fun cropAndCheck(input: CropInput) {
        val spec = input.spec
        val (whiten, enhance) = input.edits
        _state.update { it.copy(busy = true) }
        val fc = withContext(dispatcher) { processor.finalCrop(input) }
        val c = fc.bitmap
        _state.update {
            val next = it.copy(segFailed = fc.segMsg != null, segMsg = fc.segMsg, result = c)
            // This can run again for the same input (e.g. an edit switched on and straight back off);
            // only forget what was saved if the photo itself changed.
            if (input == it.savedFrom) next else next.copy(saved = emptyMap(), savedFrom = input)
        }
        val m = withContext(dispatcher) { processor.measureHead(c) }
        _state.update { it.copy(head = m) }
        // Lighting checks look at the crop before any background or light change.
        val plain = if (!whiten && !enhance && fc.turned == 0f) c else withContext(dispatcher) { processor.plainCrop(input) }
        // So does the cheek comparison: measured on the edited photo, brightening could hide side lighting.
        val cheeks = (if (plain === c) m else withContext(dispatcher) { processor.measureHead(plain) })?.cheekDiff
        _state.update { it.copy(original = if (plain === c) null else plain) }
        // Light correction that actually evened out side lighting (measured on the result) turns the original's
        // side-lighting warning into a note that the photo was edited. Otherwise the original's result stands.
        val evened0 = enhance && fc.shadowsLifted && (m?.cheekDiff ?: 1f) < 0.15f
        val photo = state.value
        val whole = fullMeasure?.takeIf { it.first === input.source }?.second
        val base = headChecks(m, spec, input.crop.zoom <= 1.01f, input.crop.offset.y >= -1f) + poseChecks(m, spec) +
            photoChecks(spec, m, plain, photo.fromCamera, photo.takenAt, input.source, whole) + withContext(dispatcher) { processor.analyze(c, plain, cheeks, spec.closeUp) }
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
        val checks = all.map { ch ->
            if (evened && ch.title.startsWith(SIDE_LIGHT)) Check(Status.CHECK, "Side lighting was evened out",
                "The original photo had uneven light, and edited photos may be rejected. Retaking while facing a window is safest.")
            else ch
        }
        _state.update { it.copy(checks = checks, busy = false).advancedIfFramed() }
    }
}
