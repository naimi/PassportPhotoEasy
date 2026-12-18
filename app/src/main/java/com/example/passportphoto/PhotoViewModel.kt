package com.example.passportphoto

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update

/** Something the UI does once, rather than state it shows. */
sealed interface UiEvent {
    data object PhotoNotOpened : UiEvent
}

/**
 * Owns the state of the photo in progress. The UI reads `state` and reports what happened through the on… functions.
 * Survives the activity being rebuilt (dark-mode switch, font size or language change, folding a foldable).
 */
class PhotoViewModel(private val images: ImageRepository, private val settings: SettingsRepository) : ViewModel() {
    private val _state = MutableStateFlow(PhotoUiState(spec = settings.loadSpec()))
    val state: StateFlow<PhotoUiState> = _state.asStateFlow()

    // Buffered, so an event sent while the screen is being rebuilt is delivered afterwards instead of lost.
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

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
            it.guide != null -> it.copy(guide = null)
            it.step == Step.CHOOSE || it.step == Step.START -> it.copy(step = Step.CHOOSE)
            it.step == Step.SAVE -> it.copy(step = Step.REVIEW)
            it.step == Step.REVIEW -> it.copy(step = Step.ADJUST)
            else -> it.copy(step = Step.START)
        }
    }

    fun onCameraOpened() = _state.update { it.copy(step = Step.CAMERA) }
    fun onGuideOpened(section: String) = _state.update { it.copy(guide = section) }
    fun onGuideClosed() = _state.update { it.copy(guide = null) }

    /** Back to Start without a photo. The enhance strength and photos per sheet are kept. */
    fun onStartOver() = _state.update {
        it.copy(
            source = null, result = null, head = null, checks = emptyList(),
            edits = it.edits.copy(whiten = false, enhance = false), step = Step.START,
        )
    }

    // ---- Photo and framing ----

    /** A photo was taken or chosen: open it, forget the previous one's results and go to Adjust. */
    fun onPhotoPicked(uri: Uri, fromCamera: Boolean) {
        _state.update { it.copy(fromCamera = fromCamera) }
        try {
            val photo = images.decode(uri)
            val takenAt = if (fromCamera) null else images.photoDate(uri)
            _state.update {
                it.copy(
                    source = photo, takenAt = takenAt,
                    result = null, head = null, checks = emptyList(), segFailed = false, ticked = emptySet(), saved = emptyMap(),
                    framing = it.framing.copy(framed = false, autoNext = true),
                    step = Step.ADJUST,
                ).centered()
            }
        } catch (e: Exception) {
            _events.trySend(UiEvent.PhotoNotOpened)
        }
    }

    fun onFrameMeasured(width: Float) = _state.update {
        val measured = it.copy(crop = it.crop.copy(frameWidth = width))
        if (it.framing.needsCenter) measured.centered() else measured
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
    fun onSaved(key: String, image: SavedImage) = _state.update { it.copy(saved = it.saved + (key to image)) }

    // ---- Temporary: results of the pipeline that still runs in App(). Goes away when it moves in here (step 3). ----

    fun onFramingStarted() = _state.update { it.centered() }

    /** Zoom and move so the head has the spec's head size and the chin sits on its chin line. */
    fun onHeadFound(m: HeadMeasure) = _state.update {
        val input = it.cropInput ?: return@update it
        val img = input.source; val spec = it.spec
        val fw = input.crop.frameWidth; val fh = input.frameHeight
        val base = coverScale(img, fw, fh)
        val target = (spec.headMin + spec.headMax) / 2f * fh          // head height on screen we want
        val z = (target / (m.head * img.height) / base).coerceIn(1f, 4f)
        val sEff = base * z
        it.copy(
            crop = it.crop.copy(zoom = z, offset = clampOff(
                Offset(fw / 2f - m.centerX * img.width * sEff, spec.chin * fh - m.chin * img.height * sEff),
                sEff, img, fw, fh,
            )),
            framing = it.framing.copy(framed = true),
        )
    }

    fun onAnalysisStarted() = _state.update { it.copy(busy = true) }

    fun onCropReady(input: CropInput, crop: FinalCrop) = _state.update {
        val next = it.copy(segFailed = crop.segMsg != null, segMsg = crop.segMsg, result = crop.bitmap)
        // The analysis also re-runs when the screen is rebuilt (theme change, coming back to the app);
        // only forget what was saved if the photo itself changed.
        if (input == it.savedFrom) next else next.copy(saved = emptyMap(), savedFrom = input)
    }

    fun onHeadMeasured(head: HeadMeasure?) = _state.update { it.copy(head = head) }
    fun onOriginalReady(original: Bitmap?) = _state.update { it.copy(original = original) }
    fun onChecksReady(checks: List<Check>) = _state.update { it.copy(checks = checks, busy = false) }

    /** A new photo whose automatic framing passes skips Adjust. Otherwise Adjust stays open for the user to fix it. */
    fun advanceIfFramed() = _state.update {
        if (it.framing.autoNext && it.framing.framed && !it.busy && it.step == Step.ADJUST && it.guide == null &&
            it.head != null && headChecks(it.head, it.spec).all { c -> c.status == Status.PASS }
        ) it.copy(framing = it.framing.copy(autoNext = false), step = Step.REVIEW) else it
    }
}
