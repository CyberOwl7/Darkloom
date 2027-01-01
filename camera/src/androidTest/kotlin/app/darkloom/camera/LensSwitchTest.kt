package app.darkloom.camera

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.hardware.camera2.CaptureResult
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import android.view.WindowManager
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
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
        deleteOwnFiles()
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        // The app keeps the screen on only while recording, and reading a video afterwards takes longer than some phones wait.
        onMain { activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    @After fun closeScreen() {
        if (::activity.isInitialized) onMain { activity.finish() }
        deleteOwnFiles()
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
        }) { video, _ ->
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
     * These need a phone with several lenses, held still in front of a lit, detailed scene. They creep over a change
     * of lens, so that two neighbouring pictures show nearly the same view and any jump is the lens. The log, under
     * LensSwitch, has the numbers for each picture.
     */
    @Test fun changingToAWiderLensShowsNoJump() = creepOver { it.zoom < 0.95f }

    @Test fun changingToALongerLensShowsNoJump() = creepOver { it.zoom > 1.05f }

    private fun creepOver(isMeant: (Lens) -> Boolean) {
        openVideo(matching = true)
        val lenses = model.features.lenses
        Log.i(TAG, lenses.joinToString { it.label + " at %.2fx".format(it.zoom) })
        assumeTrue("No such lens", lenses.any(isMeant))
        val wrong = mutableListOf<String>()
        for (lens in lenses.filter(isMeant)) {
            val from = if (lens.zoom < 1f) 0.8f else lens.zoom * 0.85f
            val to = if (lens.zoom < 1f) 1.2f else lens.zoom * 1.35f
            for (byHand in listOf(false, true)) {
                val plain = measure(from, to, byHand, matching = false)
                val title = "${lens.name}, by hand $byHand"
                var matched = measure(from, to, byHand, matching = true)
                // Sometimes a lens points elsewhere, which no matching can hide, so the brightness is measured again.
                for (again in 1..2) {
                    if (!matched.pointedAside) break
                    Log.w(TAG, "$title: the new lens pointed elsewhere, recording again")
                    matched = measure(from, to, byHand, matching = true)
                }
                if (matched.pointedAside) wrong += "$title: the lens pointed elsewhere three times"
                if (matched.changedLens && matched.biggest > 0.08f) wrong += "$title: ${matched.biggest} stops"
                if (matched.biggest > plain.biggest + 0.02f) wrong += "$title: ${plain.biggest} stops became ${matched.biggest}"
                if (matched.rate < plain.rate * 0.9f) wrong += "$title: ${plain.rate} pictures a second became ${matched.rate}"
            }
        }
        assertTrue(wrong.joinToString("; "), wrong.isEmpty())
    }

    /** What a user does: the zoom buttons, in both directions. The log says what the matching did. */
    @Test fun zoomButtonsGlideOverEveryLens() {
        openVideo(matching = true)
        val lenses = model.features.lenses
        assumeTrue("One lens", lenses.size > 1)
        onMain { model.onHidden = { Log.i(TAG, "buttons at %.2fx: $it".format(model.zoom?.zoomRatio)) } }
        record({
            for (lens in lenses + lenses.reversed()) {
                onMain { model.zoomTo(lens.zoom * 1.1f) }
                SystemClock.sleep(3_500)
            }
        }) { _, video ->
            keep(video, "buttons")
            val measured = compare("buttons", video)
            Log.i(TAG, "buttons: biggest step ${measured.biggest} stops, %.1f pictures a second".format(measured.rate))
            // The view changes so fast here that the measure itself is rough.
            assertTrue("It jumps by ${measured.biggest} stops", measured.biggest < 0.3f)
        }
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
        waitFor("RAW did not open") { !model.canPickStyle && model.surface != null }
        val wrong = mutableListOf<String>()
        for (lens in lenses) {
            onMain { model.zoomTo(lens.zoom) }
            // The camera opens again for each lens.
            SystemClock.sleep(1_000)
            waitFor({ "${lens.name} did not open: ${model.message}, at ${model.shownZoom}x" }) {
                model.surface != null && abs(model.shownZoom / lens.zoom - 1) < 0.05f
            }
            SystemClock.sleep(2_000)
            onMain { model.takePhoto() }
            waitFor("No photo through ${lens.name}") { !model.takingPhoto && !model.shutterWaiting }
            val files = ownPhotos()
            try {
                val raw = files.entries.find { it.value == RAW_TYPE }?.key
                val jpeg = files.entries.find { it.value == "image/jpeg" }?.key
                raw?.let { keep(it, "${lens.name}.dng") }
                jpeg?.let { keep(it, "${lens.name}.jpg") }
                if (raw == null || jpeg == null) {
                    wrong += "${lens.name}: saved only ${files.values}"
                    continue
                }
                val rawFocal = rawFocalLength(raw)
                val jpegFocal = focalLength(jpeg)
                val rawOpened = RawPictures.open(context.contentResolver, raw, 640)
                val jpegOpened = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, jpeg)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                // The phone may show less of the scene in its JPEG than the sensor sees, around the same middle.
                val rawPicture = (80..100).map { percent ->
                    val width = rawOpened.width * percent / 100
                    val height = rawOpened.height * percent / 100
                    small(Bitmap.createBitmap(rawOpened, (rawOpened.width - width) / 2, (rawOpened.height - height) / 2, width, height))
                }.maxBy { likeness(it, small(jpegOpened)) }
                val jpegPicture = small(jpegOpened)
                val likeness = likeness(rawPicture, jpegPicture)
                val colour = listOf(16, 8, 0).map { shift -> step(jpegPicture, rawPicture, shift) }
                Log.i(TAG, "RAW ${lens.label}: focal length $rawFocal mm, JPEG $jpegFocal mm, likeness $likeness, " +
                    "RAW brighter by $colour stops, " +
                    "opened at ${rawOpened.width}x${rawOpened.height} and ${jpegOpened.width}x${jpegOpened.height}, " +
                    "turned over ${likeness(rawPicture.reversedArray(), jpegPicture)}")
                if (abs(rawFocal / jpegFocal - 1) > 0.02 || likeness < 0.8) wrong += "${lens.name}: $rawFocal and $jpegFocal mm, likeness $likeness"
            } finally {
                files.keys.forEach { context.contentResolver.delete(it, null, null) }
            }
        }
        assertTrue(wrong.joinToString("; "), wrong.isEmpty())
    }

    /** A test that was cut off leaves its last file behind. Files of other apps are never touched. */
    private fun deleteOwnFiles() {
        for (files in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            context.contentResolver.delete(files, "${MediaColumns.OWNER_PACKAGE_NAME} = ?", arrayOf(context.packageName))
        }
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

    /** DngCreator writes the focal length in the file's first directory, where ExifInterface does not look. */
    private fun rawFocalLength(uri: Uri): Double {
        val file = ByteBuffer.wrap(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        file.order(if (file.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        val directory = file.getInt(4)
        val entries = file.getShort(directory).toInt()
        val entry = (0 until entries).map { directory + 2 + it * 12 }.find { file.getShort(it).toInt() and 0xFFFF == 0x920A } ?: return 0.0
        val value = file.getInt(entry + 8)
        return file.getInt(value).toDouble() / file.getInt(value + 4)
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

    /** [biggest] is the biggest step in brightness or colour between two pictures, in stops. [rate] is pictures a second. */
    private class Measured(val biggest: Float, val rate: Float, val pointedAside: Boolean = false, val changedLens: Boolean = false)

    private fun measure(from: Float, to: Float, byHand: Boolean, matching: Boolean): Measured {
        openVideo(matching)
        onMain { model.zoomTo(from) }
        SystemClock.sleep(2_000)
        if (byHand) onMain { model.startManualExposure() }
        SystemClock.sleep(500)
        val title = "%.2f to %.2f, by hand $byHand, matching $matching".format(from, to)
        val frames = mutableListOf<FrameReport>()
        var measured = Measured(0f, 0f)
        onMain {
            model.onFrame = { synchronized(frames) { frames += it } }
            model.onHidden = { Log.i(TAG, "$title: $it") }
        }
        record({
            val steps = 70
            for (i in 0..2 * steps) {
                val share = 1 - abs(i - steps) / steps.toFloat()
                onMain { model.pinchTo(from * (to / from).pow(share)) }
                SystemClock.sleep(33)
            }
        }) { _, video ->
            measured = compare(title, video)
            keep(video, title)
        }
        onMain { model.onFrame = null }
        val reports = synchronized(frames) { frames.toList() }
        reports.zipWithNext().withIndex().filter { (_, pair) -> pair.first.cameraId != pair.second.cameraId }
            .forEach { (i, pair) ->
                val (old, new) = pair
                Log.i(TAG, "$title: picture ${i + 1} at ${new.zoom}x, camera ${old.cameraId} to ${new.cameraId}, " +
                    "${old.exposure} to ${new.exposure}, six later ${reports.getOrNull(i + 7)?.exposure}")
                // Whether the lens's own steadying holds it to one side, or the phone uses another part of the sensor.
                for (at in listOf(i - 30, i, i + 1, i + 7, i + 31)) {
                    val result = reports.getOrNull(at)?.result ?: continue
                    Log.i(TAG, "$title: picture $at, " + LENS_KEYS.joinToString { "${it.name.substringAfter('.')} ${result.get(it)}" } +
                        ", moved by steadying " + result.get(CaptureResult.STATISTICS_OIS_SAMPLES)?.firstOrNull())
                }
            }
        Log.i(TAG, "$title: biggest step ${measured.biggest} stops, %.1f pictures a second".format(measured.rate))
        return Measured(measured.biggest, measured.rate, measured.pointedAside, reports.mapNotNull { it.cameraId }.distinct().size > 1)
    }

    /** Puts a copy in this test's own folder, to study later. It goes when the test app is removed. */
    private fun keep(file: Uri, name: String) {
        val copy = File(context.getExternalFilesDir(null), name.replace(Regex("[^A-Za-z0-9.]+"), "-"))
        context.contentResolver.openInputStream(file)!!.use { from -> copy.outputStream().use { from.copyTo(it) } }
    }

    private fun compare(title: String, video: Uri): Measured {
        var first = 0L
        var last = 0L
        var before: IntArray? = null
        var number = 0
        var biggest = 0f
        var pointedAside = false
        readVideo(context, video, WIDTH, HEIGHT) { now, timeUs ->
            if (before == null) first = timeUs
            last = timeUs
            before?.let { old ->
                // Find the same place first, or a moved edge would count as a change in brightness.
                val (x, y) = shift(old, now)
                farShift(old, now)?.let {
                    Log.w(TAG, "$title: video picture $number points elsewhere, moved $it")
                    pointedAside = true
                }
                val steps = listOf(16, 8, 0).map { shift -> step(old, now, shift, x, y) }
                biggest = maxOf(biggest, steps.maxOf { abs(it) })
                Log.i(TAG, "$title: video picture $number, %.3f %.3f %.3f stops, moved $x $y".format(*steps.toTypedArray()))
            }
            before = now
            number++
        }
        return Measured(biggest, if (last > first) (number - 1) * 1e6f / (last - first) else 0f, pointedAside)
    }

    private fun step(old: IntArray, now: IntArray, shift: Int, dx: Int = 0, dy: Int = 0): Float {
        fun level(argb: Int) = (argb shr shift) and 0xFF
        val stops = FloatArray(WIDTH * HEIGHT)
        var count = 0
        for (y in REACH until HEIGHT - REACH) for (x in REACH until WIDTH - REACH) {
            val from = level(old[y * WIDTH + x])
            val to = level(now[(y + dy) * WIDTH + x + dx])
            if (from in 13..245 && to in 13..245) stops[count++] = light[to] - light[from]
        }
        if (count == 0) return 0f
        stops.sort(0, count)
        return stops[count / 2]
    }

    /** How far the view moved, in 1/160 of its width. Looks at half the size first, because trying every place is slow. */
    private fun shift(old: IntArray, now: IntArray): Pair<Int, Int> {
        val (x, y) = bestShift(half(old), half(now), WIDTH / 2, around = 0 to 0, reach = REACH / 2 - 1, edge = REACH / 2)
        return bestShift(old, now, WIDTH, around = 2 * x to 2 * y, reach = 1, edge = REACH)
    }

    /** Where the view went if it moved over a tenth, in 1/160 of its width. Null if the pictures fit better close by. */
    private fun farShift(old: IntArray, now: IntArray): Pair<Int, Int>? {
        val before = tones(quarter(old))
        val after = tones(quarter(now))
        val width = WIDTH / 4
        val height = HEIGHT / 4
        fun difference(dx: Int, dy: Int): Float {
            val columns = maxOf(0, -dx) until minOf(width, width - dx)
            val rows = maxOf(0, -dy) until minOf(height, height - dy)
            var sum = 0f
            for (y in rows) for (x in columns) sum += abs(after[(y + dy) * width + x + dx] - before[y * width + x])
            return sum / (columns.count() * rows.count())
        }
        val close = (-3..3).minOf { x -> (-2..2).minOf { y -> difference(x, y) } }
        if (close < 0.12f) return null
        val far = (-width * 2 / 5..width * 2 / 5).flatMap { x -> (-height * 2 / 5..height * 2 / 5).map { y -> x to y } }
            .filter { (x, y) -> abs(x) > width / 10 || abs(y) > height / 10 }
            .minBy { (x, y) -> difference(x, y) }
        return if (difference(far.first, far.second) < 0.8f * close) far.first * 4 to far.second * 4 else null
    }

    /** The share of the picture that is darker than each place, so that brightness does not count. */
    private fun tones(levels: IntArray): FloatArray {
        val counts = IntArray(256)
        for (level in levels) counts[level]++
        val darker = counts.runningFold(0, Int::plus)
        return FloatArray(levels.size) { darker[levels[it]] / levels.size.toFloat() }
    }

    /** Green only. */
    private fun quarter(pixels: IntArray) = IntArray((WIDTH / 4) * (HEIGHT / 4)) {
        val corner = it / (WIDTH / 4) * 4 * WIDTH + it % (WIDTH / 4) * 4
        (0 until 16).sumOf { next -> (pixels[corner + next / 4 * WIDTH + next % 4] shr 8) and 0xFF } / 16
    }

    private fun bestShift(old: IntArray, now: IntArray, width: Int, around: Pair<Int, Int>, reach: Int, edge: Int): Pair<Int, Int> {
        fun green(pixels: IntArray, x: Int, y: Int) = (pixels[y * width + x] shr 8) and 0xFF
        val places = (-reach..reach).flatMap { x -> (-reach..reach).map { y -> around.first + x to around.second + y } }
        return places.minBy { (dx, dy) ->
            var difference = 0
            for (y in edge until old.size / width - edge step 2) for (x in edge until width - edge step 2) {
                difference += abs(green(now, x + dx, y + dy) - green(old, x, y))
            }
            difference
        }
    }

    /** Green only. */
    private fun half(pixels: IntArray) = IntArray(pixels.size / 4) {
        val corner = it / (WIDTH / 2) * 2 * WIDTH + it % (WIDTH / 2) * 2
        listOf(0, 1, WIDTH, WIDTH + 1).sumOf { next -> (pixels[corner + next] shr 8) and 0xFF } / 4 shl 8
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

    private fun record(action: () -> Unit, check: (MediaMetadataRetriever, Uri) -> Unit) {
        onMain { model.startRecording() }
        waitFor("Recording did not start") { model.recordedNs > 0 }
        action()
        onMain { model.stopRecording() }
        waitFor("No video was saved") { model.recordingState == RecordingState.IDLE }
        val uri: Uri = checkNotNull(model.lastSaved) { model.message ?: "No video" }
        try {
            MediaMetadataRetriever().use {
                it.setDataSource(context, uri)
                check(it, uri)
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) = waitFor({ failure }, condition)

    private fun waitFor(failure: () -> String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError(failure())
            SystemClock.sleep(50)
        }
    }

    /** The light behind each sRGB level, in stops. */
    private val light = FloatArray(256) { log2(LookMath.toLinear(maxOf(it, 1) / 255f)) }

    private companion object {
        const val TAG = "LensSwitch"
        const val WIDTH = 160
        const val HEIGHT = 90
        const val REACH = 8
        val LENS_KEYS = listOfNotNull(
            CaptureResult.LENS_OPTICAL_STABILIZATION_MODE, CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE, CaptureResult.LENS_STATE,
            CaptureResult.LENS_FOCUS_DISTANCE, CaptureResult.CONTROL_AF_STATE, CaptureResult.SCALER_CROP_REGION,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_SENSOR_CROP_REGION
            } else {
                null
            },
        )
    }
}
