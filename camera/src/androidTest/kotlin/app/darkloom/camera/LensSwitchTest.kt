package app.darkloom.camera

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.Quality
import androidx.compose.runtime.key
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.exifinterface.media.ExifInterface
import app.darkloom.core.LookMath
import app.darkloom.engine.RawPictures
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

/** Records with the real camera while zooming. Every video it makes is deleted again. */
@RunWith(AndroidJUnit4::class)
class LensSwitchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    @Before fun openScreen() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
    }

    @After fun closeScreen() {
        if (::activity.isInitialized) onMain { activity.finish() }
    }

    @Test fun aMatchedRecordingKeepsItsSizeWhileZooming() {
        openVideo(matching = true)
        record({
            SystemClock.sleep(500)
            // Some emulator cameras cannot zoom at all.
            val target = minOf(2f, checkNotNull(model.zoom).maxZoomRatio)
            onMain { model.zoomTo(target) }
            waitFor("The zoom did not reach $target") { abs((model.zoom?.zoomRatio ?: 0f) - target) < 0.01f }
            SystemClock.sleep(500)
        }) { video ->
            val width = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt()
            val height = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt()
            if (Quality.FHD in model.features.qualities) {
                assertEquals("The video has another size", setOf(1920, 1080), setOf(width, height))
            }
            val small = Bitmap.createScaledBitmap(checkNotNull(video.getFrameAtIndex(5)), 64, 64, true)
            val brightest = (0 until 64 * 64).maxOf { (small.getPixel(it % 64, it / 64) shr 8) and 0xFF }
            assertTrue("The video is black", brightest > 40)
        }
    }

    /**
     * Needs a phone with several lenses, held still in front of a lit, detailed scene. Creeps over every
     * change of lens, so that two neighbouring pictures show nearly the same view and any jump is the lens.
     * The log, under LensSwitch, has the numbers for each picture.
     */
    @Test fun changingLensShowsNoJump() {
        openVideo(matching = true)
        val lenses = model.features.lenses
        assumeTrue("One lens", lenses.size > 1)
        Log.i(TAG, lenses.joinToString { it.label + " at %.2fx".format(it.zoom) })
        val jumps = mutableListOf<String>()
        for (lens in lenses.filter { it.zoom != 1f }) {
            val from = if (lens.zoom < 1f) 0.8f else lens.zoom * 0.85f
            val to = if (lens.zoom < 1f) 1.2f else lens.zoom * 1.35f
            for (byHand in listOf(false, true)) for (matching in listOf(false, true)) {
                val jump = measure(from, to, byHand, matching) ?: continue
                if (matching && jump > 0.15f) jumps += "${lens.name}, by hand $byHand: $jump stops"
            }
        }
        assertTrue(jumps.joinToString("; "), jumps.isEmpty())
    }

    /**
     * Needs the same phone and scene. Each RAW photo has to come from the lens that was picked and show what the
     * JPEG beside it shows.
     */
    @Test fun eachLensTakesItsOwnRaw() {
        open(CameraMode.PHOTO)
        val lenses = model.features.lenses
        assumeTrue("One lens", lenses.size > 1)
        assumeTrue("No RAW", model.features.hasRaw)
        onMain { model.saveRaw(true) }
        val wrong = mutableListOf<String>()
        for (lens in lenses) {
            onMain { model.zoomTo(lens.zoom) }
            // The camera opens again for each lens.
            SystemClock.sleep(1_000)
            waitFor("${lens.name} did not open: ${model.message}") {
                model.surface != null && abs(model.shownZoom / lens.zoom - 1) < 0.05f
            }
            SystemClock.sleep(2_000)
            onMain { model.takePhoto() }
            waitFor("No photo through ${lens.name}") { !model.takingPhoto }
            val files = ownPhotos()
            try {
                val raw = files.entries.find { it.value == RAW_TYPE }?.key
                val jpeg = files.entries.find { it.value == "image/jpeg" }?.key
                if (raw == null || jpeg == null) {
                    wrong += "${lens.name}: saved only ${files.values}"
                    continue
                }
                val (rawFocal, jpegFocal) = listOf(raw, jpeg).map(::focalLength)
                val rawPicture = small(RawPictures.open(context.contentResolver, raw, 640))
                val jpegPicture = small(ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, jpeg)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                })
                val likeness = likeness(rawPicture, jpegPicture)
                val colour = listOf(16, 8, 0).map { shift -> step(jpegPicture, rawPicture, shift) }
                Log.i(TAG, "RAW ${lens.label}: focal length $rawFocal mm, JPEG $jpegFocal mm, likeness $likeness, " +
                    "RAW brighter by $colour stops")
                if (abs(rawFocal / jpegFocal - 1) > 0.02 || likeness < 0.8) wrong += "${lens.name}: $rawFocal and $jpegFocal mm, likeness $likeness"
            } finally {
                files.keys.forEach { context.contentResolver.delete(it, null, null) }
            }
        }
        assertTrue(wrong.joinToString("; "), wrong.isEmpty())
    }

    /** The photos this test made, with their types. */
    private fun ownPhotos(): Map<Uri, String> {
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaColumns._ID, MediaColumns.MIME_TYPE)
        return context.contentResolver.query(
            images, columns, "${MediaColumns.OWNER_PACKAGE_NAME} = ?", arrayOf(context.packageName), null,
        )?.use { rows ->
            buildMap { while (rows.moveToNext()) put(ContentUris.withAppendedId(images, rows.getLong(0)), rows.getString(1)) }
        }.orEmpty()
    }

    private fun focalLength(uri: Uri): Double = context.contentResolver.openInputStream(uri)!!.use {
        ExifInterface(it).getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
    }

    private fun small(picture: Bitmap): IntArray {
        // Upright photos are tall, and the numbers only need the same shape on both sides.
        val pixels = IntArray(WIDTH * HEIGHT)
        Bitmap.createScaledBitmap(picture, WIDTH, HEIGHT, true).getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
        return pixels
    }

    /** 1 for the same picture, around 0 for two that have nothing in common. Brightness and contrast do not count. */
    private fun likeness(one: IntArray, other: IntArray): Double {
        fun tones(pixels: IntArray): List<Double> {
            val greens = pixels.map { ((it shr 8) and 0xFF).toDouble() }
            val middle = greens.average()
            return greens.map { it - middle }
        }
        val a = tones(one)
        val b = tones(other)
        return a.indices.sumOf { a[it] * b[it] } / sqrt(a.sumOf { it * it } * b.sumOf { it * it })
    }

    /** The biggest step in brightness or colour between two pictures, or null if the lens never changed. */
    private fun measure(from: Float, to: Float, byHand: Boolean, matching: Boolean): Float? {
        openVideo(matching)
        onMain { model.zoomTo(from) }
        SystemClock.sleep(2_000)
        if (byHand) onMain { model.startManualExposure() }
        SystemClock.sleep(500)
        val title = "%.2f to %.2f, by hand $byHand, matching $matching".format(from, to)
        val frames = mutableListOf<FrameReport>()
        var biggest = 0f
        onMain { model.onFrame = { synchronized(frames) { frames += it } } }
        record({
            val steps = 120
            for (i in 0..2 * steps) {
                val share = 1 - abs(i - steps) / steps.toFloat()
                onMain { model.pinchTo(from * (to / from).pow(share)) }
                SystemClock.sleep(33)
            }
        }) { video -> biggest = compare(title, video) }
        onMain { model.onFrame = null }
        val reports = synchronized(frames) { frames.toList() }
        reports.zipWithNext().withIndex().filter { (_, pair) -> pair.first.cameraId != pair.second.cameraId }
            .forEach { (i, pair) ->
                val (old, new) = pair
                Log.i(TAG, "$title: picture ${i + 1} at ${new.zoom}x, camera ${old.cameraId} to ${new.cameraId}, " +
                    "${old.exposure} to ${new.exposure}, six later ${reports.getOrNull(i + 7)?.exposure}")
            }
        Log.i(TAG, "$title: biggest step $biggest stops")
        return biggest.takeIf { reports.mapNotNull { it.cameraId }.distinct().size > 1 }
    }

    private fun compare(title: String, video: MediaMetadataRetriever): Float {
        val count = checkNotNull(video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)).toInt()
        var before: IntArray? = null
        var biggest = 0f
        // Full-size pictures, so only a few at a time.
        for (start in 0 until count step 8) {
            video.getFramesAtIndex(start, minOf(8, count - start)).forEachIndexed { i, frame ->
                val now = IntArray(WIDTH * HEIGHT)
                Bitmap.createScaledBitmap(frame, WIDTH, HEIGHT, true).getPixels(now, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                before?.let { old ->
                    val steps = listOf(16, 8, 0).map { shift -> step(old, now, shift) }
                    biggest = maxOf(biggest, steps.maxOf { abs(it) })
                    val (x, y) = shift(old, now)
                    Log.i(TAG, "$title: video picture ${start + i}, %.3f %.3f %.3f stops, moved $x $y".format(*steps.toTypedArray()))
                }
                before = now
            }
        }
        return biggest
    }

    private fun step(old: IntArray, now: IntArray, shift: Int): Float {
        fun level(argb: Int) = (argb shr shift) and 0xFF
        val stops = old.indices.filter { level(old[it]) in 13..245 && level(now[it]) in 13..245 }
            .map { log2(LookMath.toLinear(level(now[it]) / 255f) / LookMath.toLinear(level(old[it]) / 255f)) }
        return if (stops.isEmpty()) 0f else stops.sorted()[stops.size / 2]
    }

    /** How far the view moved, in 1/160 of its width. */
    private fun shift(old: IntArray, now: IntArray): Pair<Int, Int> {
        fun green(pixels: IntArray, x: Int, y: Int) = (pixels[y * WIDTH + x] shr 8) and 0xFF
        val places = (-REACH..REACH).flatMap { x -> (-REACH..REACH).map { y -> x to y } }
        return places.minBy { (dx, dy) ->
            var difference = 0
            for (y in REACH until HEIGHT - REACH step 2) for (x in REACH until WIDTH - REACH step 2) {
                difference += abs(green(now, x + dx, y + dy) - green(old, x, y))
            }
            difference
        }
    }

    private fun openVideo(matching: Boolean) = open(CameraMode.VIDEO, matching)

    private fun open(mode: CameraMode, matching: Boolean? = null) {
        onMain {
            model = CameraModel(context)
            model.matchLenses = matching
            model.switchMode(mode)
            val shown = model
            activity.setContent { key(shown) { CameraScreen(shown, onOpenGallery = {}) } }
        }
        waitFor("The camera did not open") { model.surface != null && model.zoom != null }
        SystemClock.sleep(1_000)
    }

    private fun record(action: () -> Unit, check: (MediaMetadataRetriever) -> Unit) {
        onMain { model.startRecording() }
        waitFor("Recording did not start") { model.recordedNs > 0 }
        action()
        onMain { model.stopRecording() }
        waitFor("No video was saved") { model.recordingState == RecordingState.IDLE }
        val uri: Uri = checkNotNull(model.lastSaved) { model.message ?: "No video" }
        try {
            MediaMetadataRetriever().use {
                it.setDataSource(context, uri)
                check(it)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError(failure)
            SystemClock.sleep(50)
        }
    }

    private companion object {
        const val TAG = "LensSwitch"
        const val WIDTH = 160
        const val HEIGHT = 90
        const val REACH = 5
    }
}
