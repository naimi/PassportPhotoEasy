package com.example.passportphoto.ui

import android.net.Uri
import androidx.compose.ui.geometry.Offset
import com.example.passportphoto.model.STANDARD_35X45
import com.example.passportphoto.model.INDIA_PASSPORT_ABROAD
import com.example.passportphoto.model.SPECS
import com.example.passportphoto.model.Sections
import com.example.passportphoto.model.US_PASSPORT
import com.example.passportphoto.processing.Check
import com.example.passportphoto.processing.Edits
import com.example.passportphoto.processing.EnhanceLevel
import com.example.passportphoto.processing.SIDE_LIGHT
import com.example.passportphoto.processing.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric only provides Bitmap and Uri; ML Kit, files and settings are fakes, and time is virtual. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotoViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val processor = FakePhotoProcessor()
    private val images = FakeImageRepository()
    private val settings = FakeSettingsRepository()
    private val vm by lazy { PhotoViewModel(images, settings, processor, main.dispatcher) }   // after the rule has started
    private val s get() = vm.state.value
    private val export = US_PASSPORT.digital.first()

    /** Let `ms` pass, including what's due exactly then (advanceTimeBy stops just before it). */
    private fun TestScope.pass(ms: Long) { advanceTimeBy(ms); runCurrent() }

    private val jpeg = byteArrayOf(1, 2, 3)

    private fun TestScope.pick(fromCamera: Boolean = false) {
        if (fromCamera) { vm.onCameraOpened(); vm.onPhotoCaptured(jpeg, 90) } else vm.onPhotoPicked(Uri.EMPTY)
        runCurrent()
    }

    /** Pick a photo on a measured frame and let the checks finish. A good head ends up on Review. */
    private fun TestScope.pickAndCheck() { pick(); vm.onFrameMeasured(500f); pass(300) }

    // ---- Picking a photo ----

    @Test fun `picking a photo opens Adjust and resets previous results`() = runTest {
        pickAndCheck()
        vm.onTickChanged(1, true); vm.onNext(Step.REVIEW); runCurrent()
        vm.onSaveDigital(export); runCurrent()
        val first = s.source
        assertTrue(s.result != null && s.head != null && s.checks.isNotEmpty() && s.saved.isNotEmpty())

        pick()

        assertEquals(Step.ADJUST, s.step)
        assertNotSame(first, s.source)
        assertNull(s.result); assertNull(s.head)
        assertTrue(s.checks.isEmpty() && s.ticked.isEmpty() && s.saved.isEmpty())
    }

    @Test fun `only gallery photos have a date`() = runTest {
        pick(fromCamera = false); assertEquals(7L, s.takenAt); assertEquals("Choose another", s.retakeLabel)
        pick(fromCamera = true); assertNull(s.takenAt); assertEquals("Retake", s.retakeLabel)
    }

    @Test fun `a photo that can't be opened is reported and changes nothing`() = runTest {
        pick(fromCamera = true); val before = s
        images.openFails = true
        pick(fromCamera = false)
        assertEquals(before, s.copy(events = before.events))
        assertEquals(listOf(UiEvent.PhotoNotOpened), s.events)
    }

    @Test fun `a photo is dropped if the user moves on before it's open`() = runTest {
        vm.onNext(Step.CHOOSE)
        images.openGate = CompletableDeferred()
        pick(); assertEquals(Step.START, s.step)
        vm.onBack(); images.openGate!!.complete(Unit); runCurrent()
        assertEquals(Step.CHOOSE, s.step); assertNull(s.source)
    }

    @Test fun `a photo taken is saved with its rotation, then opened`() = runTest {
        images.openGate = CompletableDeferred()
        pick(fromCamera = true)
        assertSame(jpeg, images.shots.single().first); assertEquals(90, images.shots.single().second)
        assertTrue(s.openingShot); assertEquals(Step.CAMERA, s.step)
        images.openGate!!.complete(Unit); runCurrent()
        assertFalse(s.openingShot); assertEquals(Step.ADJUST, s.step)
    }

    @Test fun `a photo that can't be saved or opened leaves the camera ready`() = runTest {
        images.shotFails = true; pick(fromCamera = true)
        assertEquals(Step.CAMERA, s.step); assertFalse(s.openingShot)
        images.shotFails = false; images.openFails = true; pick(fromCamera = true)
        assertEquals(Step.CAMERA, s.step); assertFalse(s.openingShot)
        assertEquals(listOf(UiEvent.PhotoNotTaken, UiEvent.PhotoNotOpened), s.events)
    }

    @Test fun `closing the camera drops its photo, even if it's opened again`() = runTest {
        images.openGate = CompletableDeferred()
        pick(fromCamera = true); vm.onBack()
        vm.onPhotoCaptured(jpeg, 0); runCurrent(); assertEquals(1, images.shots.size)
        vm.onCameraOpened(); assertFalse(s.openingShot)
        images.openGate!!.complete(Unit); runCurrent()
        assertEquals(Step.CAMERA, s.step); assertNull(s.source)
    }

    // ---- Crop and checks ----

    @Test fun `toggling whiten re-runs the analysis only after 300 ms`() = runTest {
        pickAndCheck(); processor.crops.clear()
        vm.onWhitenChanged(true)
        pass(299); assertEquals(0, processor.crops.size)
        pass(1); assertEquals(1, processor.crops.size)
        assertTrue(processor.crops.single().edits.whiten); assertFalse(s.busy)
        assertSame(processor.plain, s.original)
    }

    @Test fun `rapid changes run the analysis once, with the last values`() = runTest {
        pickAndCheck(); processor.crops.clear()
        vm.onWhitenChanged(true); pass(200)
        vm.onEnhanceChanged(true); pass(200)
        vm.onEnhanceLevelChanged(EnhanceLevel.entries.last()); pass(299)
        assertEquals(0, processor.crops.size)
        pass(1000)
        assertEquals(Edits(whiten = true, enhance = true, EnhanceLevel.entries.last()), processor.crops.single().edits)
    }

    @Test fun `a change during analysis drops the old result`() = runTest {
        pickAndCheck(); val before = s.result
        val gate = CompletableDeferred<Unit>(); processor.cropGate = gate
        vm.onWhitenChanged(true); pass(300); assertTrue(s.busy)
        vm.onEnhanceChanged(true); processor.cropGate = null; gate.complete(Unit)
        pass(299); assertSame(before, s.result); assertTrue(s.busy)
        pass(1); assertNotSame(before, s.result); assertFalse(s.busy)
    }

    @Test fun `saved images are forgotten only when the photo changes`() = runTest {
        pickAndCheck(); vm.onSaveDigital(export); runCurrent(); assertEquals(1, s.saved.size)
        vm.onWhitenChanged(true); runCurrent(); vm.onWhitenChanged(false); pass(300); assertEquals(1, s.saved.size)
        vm.onWhitenChanged(true); pass(300); assertEquals(0, s.saved.size)
    }

    @Test fun `enhanced photos always carry a note`() = runTest {
        pickAndCheck()
        processor.checks = listOf(Check(Status.FIX, "$SIDE_LIGHT is much brighter"))
        fun titles() = s.checks.map { it.title }

        vm.onEnhanceChanged(true); pass(300)
        assertTrue("Photo was enhanced" in titles())

        processor.head = GOOD_HEAD.copy(cheekDiff = 0.05f); processor.shadowsLifted = true
        vm.onEnhanceLevelChanged(EnhanceLevel.entries.last()); pass(300)
        assertTrue("Side lighting was evened out" in titles()); assertFalse("Photo was enhanced" in titles())

        processor.turned = 4f
        vm.onEnhanceLevelChanged(EnhanceLevel.entries.first()); pass(300)
        assertTrue("Turned 4° to level your eyes" in titles())
    }

    // ---- Automatic framing and advance ----

    @Test fun `passing automatic framing goes to Review`() = runTest {
        pick(); assertFalse(s.framing.framed)          // the frame hasn't been measured yet
        vm.onFrameMeasured(500f); runCurrent()
        assertTrue(s.framing.framed); assertEquals(Step.ADJUST, s.step)
        pass(300); assertEquals(Step.REVIEW, s.step)
    }

    @Test fun `a manual gesture prevents the advance`() = runTest {
        pick(); vm.onFrameMeasured(500f); runCurrent()
        vm.onGesture(Offset(9f, 9f), Offset(3f, 3f), 1.1f); pass(1000)
        assertEquals(1, processor.crops.size); assertEquals(Step.ADJUST, s.step)
    }

    @Test fun `no face stays on Adjust`() = runTest {
        processor.head = null
        pickAndCheck()
        assertFalse(s.framing.framed); assertFalse(s.busy); assertEquals(Step.ADJUST, s.step)
    }

    @Test fun `open guidelines hold the advance until they close`() = runTest {
        pick(); vm.onGuideOpened(Sections.SIZE); vm.onFrameMeasured(500f); pass(1000)
        assertEquals(Step.ADJUST, s.step)
        vm.onGuideClosed(); assertEquals(Step.REVIEW, s.step)
    }

    @Test fun `changing the size frames again without measuring the photo again`() = runTest {
        pickAndCheck(); val photo = s.source
        vm.onSpecSelected(STANDARD_35X45); pass(300)
        assertEquals(1, processor.measured.count { it === photo })
        assertEquals(STANDARD_35X45, settings.spec)
    }

    @Test fun `only a new frame width replaces manual framing`() = runTest {
        pickAndCheck(); val framed = s.crop
        vm.onGesture(Offset.Zero, Offset(-5f, -5f), 1.5f); vm.onFrameMeasured(500f); runCurrent()
        assertNotEquals(framed.zoom, s.crop.zoom)
        vm.onFrameMeasured(1000f); runCurrent()
        assertEquals(framed.zoom, s.crop.zoom, 1e-4f)
        assertEquals(framed.offset.y * 2, s.crop.offset.y, 0.1f)
    }

    // ---- Navigation ----

    @Test fun `back follows the steps and closes guidelines first`() = runTest {
        pickAndCheck(); vm.onNext(Step.REVIEW); assertEquals(Step.SAVE, s.step)
        vm.onGuideOpened(Sections.PRINTING)
        vm.onBack(); assertNull(s.guide); assertEquals(Step.SAVE, s.step)
        for (step in listOf(Step.REVIEW, Step.ADJUST, Step.START, Step.CHOOSE)) { vm.onBack(); assertEquals(step, s.step) }
        vm.onCameraOpened(); vm.onBack(); assertEquals(Step.START, s.step)
    }

    @Test fun `a late Next can't skip Review`() = runTest {
        pickAndCheck(); assertEquals(Step.REVIEW, s.step)
        vm.onNext(Step.ADJUST); assertEquals(Step.REVIEW, s.step)
    }

    @Test fun `start over goes back to Start without a photo`() = runTest {
        pickAndCheck(); vm.onWhitenChanged(true); vm.onEnhanceChanged(true); vm.onNext(Step.REVIEW)
        vm.onStartOver(); processor.crops.clear(); pass(1000)
        assertEquals(Step.START, s.step)
        assertNull(s.source); assertNull(s.result); assertNull(s.head); assertTrue(s.checks.isEmpty())
        assertFalse(s.edits.whiten); assertFalse(s.edits.enhance)
        assertEquals("analysis was cancelled", 0, processor.crops.size)
    }

    // ---- Save ----

    @Test fun `one save at a time, and it finishes after leaving Save`() = runTest {
        pickAndCheck(); vm.onNext(Step.REVIEW); runCurrent()
        images.saveGate = CompletableDeferred()
        vm.onSaveDigital(export); vm.onSaveDigital(export); vm.onSavePrintSheet(); runCurrent()
        assertFalse(s.canSave)
        vm.onBack(); images.saveGate!!.complete(Unit); runCurrent()
        assertEquals(1, images.digitalSaves.size); assertEquals(0, images.printSaves.size)
        assertEquals(setOf(export.label), s.saved.keys); assertTrue(s.canSave)
    }

    @Test fun `a save of a replaced photo isn't shown for the new one`() = runTest {
        pickAndCheck()
        images.saveGate = CompletableDeferred()
        vm.onSaveDigital(export); runCurrent()
        pick(); images.saveGate!!.complete(Unit); runCurrent()
        assertTrue(s.saved.isEmpty()); assertFalse(s.saving)
    }

    @Test fun `print sheet exists only on Save and follows the layout`() = runTest {
        pickAndCheck(); assertNull(s.printSheet)
        vm.onNext(Step.REVIEW); runCurrent(); vm.onSavePrintSheet(); runCurrent()
        vm.onFourUpChanged(true); runCurrent(); vm.onSavePrintSheet(); runCurrent()
        assertEquals(listOf(2, 4), images.printSaves)
        assertEquals(setOf(printKey(false), printKey(true)), s.saved.keys)
        vm.onBack(); runCurrent(); assertNull(s.printSheet)
    }

    @Test fun `the digital photo saved is the one Review shows`() = runTest {
        pickAndCheck()
        for (spec in SPECS) {
            vm.onSpecSelected(spec); pass(300)
            vm.onSaveDigital(spec.digital.single()); runCurrent()
            assertSame(spec.name, s.result, images.digitalPhotos.last())
        }
    }

    @Test fun `an Indian photo framed automatically goes on to Review`() = runTest {
        settings.spec = INDIA_PASSPORT_ABROAD
        processor.head = GOOD_HEAD.copy(top = 0.035f, chin = 0.86f, eyes = 0.47f)
        pickAndCheck()
        assertEquals(Step.REVIEW, s.step)
    }

    @Test fun `failed saves are reported`() = runTest {
        images.saveFails = true
        pickAndCheck(); vm.onNext(Step.REVIEW); runCurrent()
        vm.onSaveDigital(export); runCurrent(); vm.onSavePrintSheet(); runCurrent()
        assertEquals(listOf(UiEvent.PhotoNotSaved, UiEvent.PrintSheetNotSaved), s.events)
        vm.onEventHandled(UiEvent.PhotoNotSaved); assertEquals(listOf(UiEvent.PrintSheetNotSaved), s.events)
        assertTrue(s.saved.isEmpty()); assertTrue(s.canSave)
    }
}
