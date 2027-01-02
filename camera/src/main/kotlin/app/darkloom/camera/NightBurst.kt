package app.darkloom.camera

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.DataSpace
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.CameraInfo
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import app.darkloom.core.BurstContrast
import app.darkloom.core.BurstFrame
import app.darkloom.core.BurstMerge
import app.darkloom.core.CameraTuning
import app.darkloom.core.NightLight
import app.darkloom.core.Scene
import app.darkloom.core.Shot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/** What the camera had settled on when the shutter was pressed, so that a burst need not wait for it again. */
internal class BurstStart(
    /** ISO times seconds. */
    val light: Float,
    val gains: RggbChannelVector,
    val transform: ColorSpaceTransform,
    /** In dioptres, or null for a lens that cannot be set. */
    val focus: Float?,
) {
    companion object {
        /** Whether the camera lets an app set everything a burst needs. */
        fun isPossible(info: CameraInfo): Boolean {
            val abilities = info.cameraCharacteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return false
            val isPossible = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in abilities &&
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in abilities &&
                plainProcessing(info).curve != null && largestYuv(info) != null
            if (!isPossible) Log.i("NightBurst", "Not possible: abilities ${abilities.toList()}, ${plainProcessing(info)}, ${largestYuv(info)}")
            return isPossible
        }

        /** Returns null if the camera did not say enough about its last picture. */
        fun of(frame: FrameReport?, info: CameraInfo): BurstStart? {
            val exposure = frame?.exposure ?: return null
            // Automatic exposure may brighten the picture after the sensor. By hand, that is off.
            val boost = (frame.result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100f
            return BurstStart(
                light = exposure.iso * boost * (exposure.shutterNs / 1e9f),
                gains = frame.result.get(CaptureResult.COLOR_CORRECTION_GAINS) ?: return null,
                transform = frame.result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM) ?: return null,
                focus = frame.focus?.takeIf { manualLimits(info).closestFocus != null },
            )
        }
    }
}

/** How much the camera can brighten a picture after the sensor, in percent. Null if it cannot. */
internal fun boosts(info: CameraInfo): IntRange? = info.cameraCharacteristics
    .get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE)?.let { it.lower..minOf(it.upper, MOST_BOOST) }

/** More would only make the grain brighter, which can be done after merging. */
private const val MOST_BOOST = 400

private fun largestYuv(info: CameraInfo) = info.cameraCharacteristics
    .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    ?.getOutputSizes(ImageFormat.YUV_420_888)?.maxByOrNull { it.width.toLong() * it.height }

/**
 * One night photo made from several full-size pictures. Bind [useCase], set the camera to [plan], then wait for
 * [awaitPictures] and call [end]. [merge] may run meanwhile. The pictures stay in the camera's own memory until they
 * are merged, because there is no room for copies.
 */
internal class NightBurst(
    private val plan: BurstPlan,
    private val zoom: Float,
    /** Lets a test keep the pictures as they came, for tuning the merging on a PC. */
    private val keepIn: File? = null,
) {
    private class Picture(val image: ImageProxy, val report: FrameReport)

    private val ready = Channel<Picture>(Channel.UNLIMITED)
    private val all = CompletableDeferred<Unit>()
    /** Pictures whose exposure is not known yet. */
    private val waiting = ArrayDeque<ImageProxy>()
    private val reports = mutableMapOf<Long, FrameReport>()
    private var newestReport = 0L
    private var taken = 0
    private var skipped = 0
    private var hasEnded = false

    /** Give this to the camera, because a picture counts only once its exposure is known. */
    val watcher = FrameWatcher { onReport(it) }

    fun useCase(info: CameraInfo, rotation: Int): ImageAnalysis {
        val size = checkNotNull(largestYuv(info))
        return ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                ).build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_BLOCK_PRODUCER)
            // All of them can be waiting to be merged, while the camera works on the next.
            .setImageQueueDepth(plan.pictures + SPARE)
            .setTargetRotation(rotation)
            .build()
            .apply { setAnalyzer(Dispatchers.Default.limitedParallelism(1).asExecutor(), ::onImage) }
    }

    /** Returns whether there are enough pictures for a photo, which there can be even if the time ran out. */
    suspend fun awaitPictures(longestMs: Long): Boolean {
        withTimeoutOrNull(longestMs) { all.await() }
        return synchronized(this) { taken >= BurstMerge.FEWEST }
    }

    /** No more pictures. Call it before closing the camera. */
    @Synchronized fun end() {
        if (hasEnded) return
        hasEnded = true
        waiting.forEach { it.close() }
        waiting.clear()
        ready.close()
        Log.i(TAG, "Took $taken of ${plan.pictures} pictures with $plan, skipped $skipped")
    }

    @Synchronized private fun onImage(image: ImageProxy) {
        if (hasEnded) return image.close()
        waiting += image
        match()
    }

    @Synchronized private fun onReport(report: FrameReport) {
        if (hasEnded) return
        reports[report.timestampNs] = report
        newestReport = maxOf(newestReport, report.timestampNs)
        match()
    }

    private fun match() {
        while (waiting.isNotEmpty()) {
            val time = waiting.first().imageInfo.timestamp
            val report = reports.remove(time)
            // Reports come in order, so this one may still follow.
            if (report == null && time > newestReport) return
            val image = waiting.removeFirst()
            if (report != null && taken < plan.pictures && isWanted(report)) {
                taken++
                ready.trySend(Picture(image, report))
                if (taken == plan.pictures) all.complete(Unit)
            } else {
                skipped++
                image.close()
            }
        }
    }

    /** The first pictures still have the old settings, or a lens on its way. */
    private fun isWanted(report: FrameReport): Boolean {
        val exposure = report.exposure ?: return false
        return isNear(exposure.shutterNs.toFloat(), plan.exposure.shutterNs.toFloat()) &&
            isNear(exposure.iso.toFloat(), plan.exposure.iso.toFloat()) &&
            (report.zoom == null || isNear(report.zoom, zoom)) &&
            report.result.get(CaptureResult.LENS_STATE) != CaptureResult.LENS_STATE_MOVING
    }

    private fun isNear(value: Float, wanted: Float) = abs(value - wanted) <= wanted * 0.1f

    class Merged(val photo: Bitmap, val shot: Shot, val iso: Int)

    /**
     * Returns the upright photo once [end] was called, or null if there were too few pictures. [asked] is how many
     * stops brighter the user set the camera.
     */
    suspend fun merge(asked: Float, tuning: CameraTuning, contrast: BurstContrast): Merged? = withContext(Dispatchers.Default) {
        // Stays open to the end, in case the others do not fit on it.
        var first: Picture? = null
        try {
            val start = SystemClock.uptimeMillis()
            var merge: BurstMerge? = null
            var number = 0
            for (picture in ready) {
                if (first == null) {
                    first = picture
                    Log.i(TAG, "Colour: ${picture.report.colour()}, boost ${picture.report.result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)}")
                }
                keepIn?.let { picture.keep(it, number++) }
                try {
                    val merging = merge ?: BurstMerge(picture.image.width, picture.image.height).also { merge = it }
                    merging.add(picture.frame())
                } finally {
                    if (picture !== first) picture.image.close()
                }
            }
            val one = first ?: return@withContext null
            if (synchronized(this@NightBurst) { taken < BurstMerge.FEWEST }) return@withContext null
            val brightening = NightLight.stops(Scene.of(one.image.greys()), asked, tuning).coerceIn(0f, MOST_BRIGHTENING)
            val added = SystemClock.uptimeMillis()
            val used = merge?.merged ?: 0
            val photo = merge?.photo(one.image, brightening, contrast) ?: run {
                // Everything moved. One picture, merged with itself, is better than no photo.
                merge = null
                val alone = BurstMerge(one.image.width, one.image.height)
                repeat(BurstMerge.FEWEST) { alone.add(one.frame()) }
                alone.photo(one.image, brightening, contrast)
            } ?: return@withContext null
            Log.i(
                TAG,
                "Merged $used pictures of ${one.image.width}x${one.image.height} in ${added - start} ms, finished in " +
                    "${SystemClock.uptimeMillis() - added}, $brightening stops brighter",
            )
            Merged(photo, one.report.shot(), plan.fullIso / maxOf(used, 1))
        } finally {
            first?.image?.close()
            // Left over only if merging failed.
            while (true) (ready.tryReceive().getOrNull() ?: break).image.close()
        }
    }

    private fun Picture.frame(): BurstFrame {
        val (y, u, v) = image.planes
        val exposure = checkNotNull(report.exposure)
        return BurstFrame(
            y.buffer, y.rowStride, u.buffer, v.buffer, u.rowStride, u.pixelStride,
            exposure = exposure.iso * (exposure.shutterNs / 1e9f), isLimited = image.isLimited(),
        )
    }

    private fun FrameReport.colour() = "black level ${result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.toList()}, " +
        "gains ${result.get(CaptureResult.COLOR_CORRECTION_GAINS)}, matrix ${result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)}"

    private fun Picture.keep(folder: File, number: Int) {
        val about = StringBuilder("$number ${image.width}x${image.height} turn ${image.imageInfo.rotationDegrees} ")
        about.append("taken ${report.timestampNs} iso ${report.exposure?.iso} shutter ${report.exposure?.shutterNs} limited ${image.isLimited()}")
        for ((i, plane) in image.planes.withIndex()) {
            about.append(" plane$i row ${plane.rowStride} pixel ${plane.pixelStride}")
            FileOutputStream(File(folder, "$number-$i.raw")).channel.use { it.write(plane.buffer.duplicate().apply { rewind() }) }
        }
        File(folder, "about.txt").appendText("$about ${report.colour()}\n")
    }

    private fun FrameReport.shot() = Shot(
        seconds = exposure?.let { it.shutterNs / 1e9 },
        aperture = result.get(CaptureResult.LENS_APERTURE)?.toDouble(),
        iso = exposure?.let { plan.fullIso },
        focalLength = result.get(CaptureResult.LENS_FOCAL_LENGTH)?.toDouble(),
    )

    private fun BurstMerge.photo(like: ImageProxy, brightening: Float, contrast: BurstContrast): Bitmap? {
        val lying = Bitmap.createBitmap(like.width, like.height, Bitmap.Config.ARGB_8888)
        if (!finish(brightening, contrast) { y, rows, pixels -> lying.setPixels(pixels, 0, like.width, 0, y, like.width, rows) }) {
            lying.recycle()
            return null
        }
        val turn = like.imageInfo.rotationDegrees
        if (turn == 0) return lying
        val upright = Bitmap.createBitmap(lying, 0, 0, lying.width, lying.height, Matrix().apply { postRotate(turn.toFloat()) }, false)
        lying.recycle()
        return upright
    }

    private companion object {
        const val TAG = "NightBurst"
        const val SPARE = 4
        const val MOST_BRIGHTENING = 3f
    }
}

/** A small copy of the picture in black and white, which is all that brightness needs. */
internal fun ImageProxy.greys(): IntArray {
    val plane = planes[0]
    val isLimited = isLimited()
    return IntArray(SMALL_WIDTH * SMALL_HEIGHT) { i ->
        val x = (i % SMALL_WIDTH) * width / SMALL_WIDTH
        val y = (i / SMALL_WIDTH) * height / SMALL_HEIGHT
        val stored = plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xFF
        val tone = if (isLimited) ((stored - 16) * 255 / 219).coerceIn(0, 255) else stored
        Color.rgb(tone, tone, tone)
    }
}

/** Whether tones run from 16 to 235 instead of 0 to 255. */
// Lint does not know that an image's data space is one of the DataSpace numbers.
@SuppressLint("WrongConstant")
@OptIn(ExperimentalGetImage::class)
private fun ImageProxy.isLimited() = image?.let { DataSpace.getRange(it.dataSpace) == DataSpace.RANGE_LIMITED } == true

private const val SMALL_WIDTH = 64
private const val SMALL_HEIGHT = 48
