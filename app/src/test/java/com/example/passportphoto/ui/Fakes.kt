package com.example.passportphoto.ui

import android.graphics.Bitmap
import android.net.Uri
import com.example.passportphoto.data.ImageRepository
import com.example.passportphoto.data.SavedImage
import com.example.passportphoto.data.SettingsRepository
import com.example.passportphoto.model.DigitalExport
import com.example.passportphoto.model.HeadMeasure
import com.example.passportphoto.model.PhotoSpec
import com.example.passportphoto.model.US_PASSPORT
import com.example.passportphoto.processing.Check
import com.example.passportphoto.processing.CropInput
import com.example.passportphoto.processing.FinalCrop
import com.example.passportphoto.processing.PhotoProcessor
import com.example.passportphoto.processing.Status
import kotlinx.coroutines.CompletableDeferred

fun testPhoto(): Bitmap = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)

/** A head that passes every size and position check for the US passport. */
val GOOD_HEAD = HeadMeasure(top = US_PASSPORT.chin - 0.6f, chin = US_PASSPORT.chin, eyes = 0.4f)

/** Image processing with made-up results and no ML Kit. */
class FakePhotoProcessor : PhotoProcessor {
    var head: HeadMeasure? = GOOD_HEAD
    var checks = listOf(Check(Status.PASS, "ok"))
    var shadowsLifted = false
    var turned = 0f
    var cropGate: CompletableDeferred<Unit>? = null      // set to hold finalCrop until completed
    val plain = testPhoto()
    val crops = mutableListOf<CropInput>()               // one per analysis run
    val measured = mutableListOf<Bitmap>()

    override suspend fun measureHead(photo: Bitmap): HeadMeasure? { measured += photo; return head }
    override suspend fun finalCrop(input: CropInput): FinalCrop {
        crops += input
        cropGate?.await()
        return FinalCrop(testPhoto(), null, shadowsLifted, turned)
    }
    override fun plainCrop(input: CropInput) = plain
    override fun analyze(result: Bitmap, plain: Bitmap, cheekDiff: Float?, closeUp: Boolean) = checks
    override fun renderPrintSheet(photo: Bitmap, spec: PhotoSpec, fourUp: Boolean) = photo
}

class FakeImageRepository : ImageRepository {
    var openFails = false
    var openGate: CompletableDeferred<Unit>? = null      // set to hold decode until completed
    var shotFails = false
    val shots = mutableListOf<Pair<ByteArray, Int>>()     // bytes and rotation
    var saveFails = false
    var saveGate: CompletableDeferred<Unit>? = null      // set to hold savePhoto until completed
    val digitalSaves = mutableListOf<DigitalExport>()
    val digitalPhotos = mutableListOf<Bitmap>()
    val printSaves = mutableListOf<Int>()                // copies per sheet

    override suspend fun decode(uri: Uri): Bitmap {
        openGate?.await()
        if (openFails) throw java.io.IOException("can't open")
        return testPhoto()
    }
    override suspend fun photoDate(uri: Uri) = 7L
    override suspend fun saveShot(jpeg: ByteArray, rotation: Int): Uri? { shots += jpeg to rotation; return if (shotFails) null else Uri.EMPTY }
    override suspend fun savePhoto(photo: Bitmap, export: DigitalExport): SavedImage? {
        digitalSaves += export; digitalPhotos += photo
        saveGate?.await()
        return image()
    }
    override suspend fun savePrintSheet(sheet: Bitmap, copies: Int): SavedImage? { printSaves += copies; return image() }
    override suspend fun saveTestCopies(original: Bitmap, after: Bitmap, before: () -> Bitmap) {}
    private fun image() = if (saveFails) null else SavedImage(Uri.EMPTY, "saved")
}

class FakeSettingsRepository(var spec: PhotoSpec = US_PASSPORT) : SettingsRepository {
    override fun loadSpec() = spec
    override fun saveSpec(spec: PhotoSpec) { this.spec = spec }
    override var voice = false
    override var autoCapture = true
}
