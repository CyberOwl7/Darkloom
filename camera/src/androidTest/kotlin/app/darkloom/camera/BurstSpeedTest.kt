package app.darkloom.camera

import android.Manifest
import android.content.Intent
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Measures how fast the camera delivers full-size pictures in a row, with the exposure set by hand. It
 * only writes to the log, unless asked to keep a burst. Use it on a real phone: an emulator's numbers mean nothing.
 */
@RunWith(AndroidJUnit4::class)
class BurstSpeedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val background = Executors.newSingleThreadExecutor()
    private val screenThread = HandlerThread("screen").apply { start() }
    private lateinit var activity: ComponentActivity
    private lateinit var provider: ProcessCameraProvider
    private var screen: ImageReader? = null

    /** When each preview picture was taken. */
    private val shown = Collections.synchronizedList(mutableListOf<Long>())
    private val exposures: MutableMap<Long, ManualSettings.Exposure> = ConcurrentHashMap()

    @Before fun open() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
    }

    @After fun close() {
        if (::activity.isInitialized) onMain {
            provider.unbindAll()
            activity.finish()
        }
        screen?.close()
        screenThread.quitSafely()
        background.shutdown()
    }

    @Test fun aStreamOfFullSizePictures() {
        val largest = largestYuv()
        for (shutterNs in SHUTTERS) {
            val seen = CopyOnWriteArrayList<Seen>()
            val stream = fullSizeStream(largest) { seen += it.seen() }
            val camera = bind("Stream", stream) ?: return
            expose(camera, shutterNs)
            waitFor { seen.count { it.hasShutter(shutterNs) } >= PICTURES }
            Log.i(TAG, "${shutterLabel(shutterNs)}: ${seen.size} pictures came, with ${seen.groupingBy { it.exposure }.eachCount()}")
            report("Stream, asked for $largest", shutterNs, seen.filter { it.hasShutter(shutterNs) }.take(PICTURES))
            onMain { provider.unbindAll() }
        }
    }

    /**
     * Keeps one burst as raw planes, for tuning the merging on a PC. Runs only with `-e keepBurst true`. The files show
     * whatever is before the camera and stay in this test app's own folder, until it is uninstalled.
     */
    @Test fun keepOneBurst() {
        assumeTrue("Not asked to keep pictures", InstrumentationRegistry.getArguments().getString("keepBurst") == "true")
        val shutterNs = InstrumentationRegistry.getArguments().getString("shutterNs")?.toLong() ?: SHUTTERS.first()
        val folder = File(context.getExternalFilesDir(null), "burst").apply {
            deleteRecursively()
            mkdirs()
        }
        val about = StringBuilder()
        val done = CountDownLatch(PICTURES)
        var kept = 0
        val stream = fullSizeStream(largestYuv()) { picture ->
            picture.use {
                if (kept == PICTURES) return@fullSizeStream
                val exposure = exposureOf(it)
                if (exposure == null || !isNear(exposure.shutterNs, shutterNs)) return@fullSizeStream
                about.append("$kept ${it.width}x${it.height} turn ${it.imageInfo.rotationDegrees} taken ${it.imageInfo.timestamp} ")
                about.append("iso ${exposure.iso} shutter ${exposure.shutterNs} ${it.dataSpace()}")
                for ((i, plane) in it.planes.withIndex()) {
                    about.append(" plane$i row ${plane.rowStride} pixel ${plane.pixelStride}")
                    FileOutputStream(File(folder, "$kept-$i.raw")).channel.use { file -> file.write(plane.buffer.duplicate().apply { rewind() }) }
                }
                about.append("\n")
                kept++
                done.countDown()
            }
        }
        val camera = bind("Keeping a burst", stream) ?: return
        expose(camera, shutterNs)
        done.await(20, TimeUnit.SECONDS)
        onMain { provider.unbindAll() }
        background.submit { }.get()
        File(folder, "about.txt").writeText(about.toString())
        Log.i(TAG, "Kept $kept pictures in $folder. Writing them takes time, so their gaps are not the camera's.")
    }

    @Test fun photosOneAfterAnother() {
        val info = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        val formats = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        for ((name, format) in listOf("JPEG" to ImageCapture.OUTPUT_FORMAT_JPEG, "RAW" to ImageCapture.OUTPUT_FORMAT_RAW)) {
            if (format !in formats) {
                Log.i(TAG, "Photos, $name: not offered")
                continue
            }
            for (shutterNs in SHUTTERS) {
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setOutputFormat(format)
                    .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                    .build()
                val camera = bind("Photos, $name", capture) ?: continue
                expose(camera, shutterNs)
                waitFor { exposures.values.any { isNear(it.shutterNs, shutterNs) } }
                val seen = CopyOnWriteArrayList<Seen>()
                val failures = Collections.synchronizedList(mutableListOf<String>())
                onMain {
                    repeat(PICTURES) {
                        capture.takePicture(background, object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                seen += image.seen()
                            }

                            override fun onError(exception: ImageCaptureException) {
                                failures += "${exception.message}"
                            }
                        })
                    }
                }
                waitFor { seen.size + failures.size >= PICTURES }
                if (failures.isNotEmpty()) Log.i(TAG, "Photos, $name: failed $failures")
                report("Photos, $name", shutterNs, seen.toList())
                onMain { provider.unbindAll() }
            }
        }
    }

    private class Seen(val takenNs: Long, val arrivedMs: Long, val size: String, val exposure: ManualSettings.Exposure?) {
        fun hasShutter(ns: Long) = exposure != null && isNear(exposure.shutterNs, ns)
    }

    private fun fullSizeStream(size: Size, onPicture: (ImageProxy) -> Unit) = ImageAnalysis.Builder()
        .setResolutionSelector(
            ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
            ).build(),
        )
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_BLOCK_PRODUCER)
        .build()
        .apply { setAnalyzer(background, onPicture) }

    /** The camera may report it after the picture itself, even after the next one was taken. */
    private fun exposureOf(picture: ImageProxy): ManualSettings.Exposure? {
        val end = SystemClock.uptimeMillis() + 600
        while (picture.imageInfo.timestamp !in exposures && SystemClock.uptimeMillis() < end) SystemClock.sleep(2)
        return exposures[picture.imageInfo.timestamp]
    }

    private fun ImageProxy.seen(): Seen = use {
        val arrived = SystemClock.uptimeMillis()
        Seen(it.imageInfo.timestamp, arrived, "${it.width}x${it.height}", exposureOf(it))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun ImageProxy.dataSpace() = "dataSpace ${image?.dataSpace}"

    private fun report(name: String, shutterNs: Long, seen: List<Seen>) {
        val gaps = seen.zipWithNext { a, b -> (b.takenNs - a.takenNs) / 1_000_000 }
        val first = seen.firstOrNull()
        val last = seen.lastOrNull()
        val preview = synchronized(shown) { shown.count { first != null && last != null && it in first.takenNs..last.takenNs } }
        Log.i(
            TAG,
            "$name, ${shutterLabel(shutterNs)}: ${seen.size} pictures of ${first?.size}, taken $gaps ms apart, " +
                "the last arrived ${if (first != null && last != null) last.arrivedMs - first.arrivedMs else 0} ms after the first, " +
                "meanwhile $preview preview pictures",
        )
        for (one in seen) Log.i(TAG, "  taken ${one.takenNs}, ISO ${one.exposure?.iso}, ${one.exposure?.shutterNs} ns")
    }

    /** Null if the camera refuses this beside a preview. */
    private fun bind(name: String, use: UseCase): Camera? {
        exposures.clear()
        shown.clear()
        var camera: Camera? = null
        onMain {
            val preview = Preview.Builder().build()
            preview.setSurfaceProvider { request ->
                val size = request.resolution
                val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, 3)
                reader.setOnImageAvailableListener({ it.acquireLatestImage()?.use { image -> shown += image.timestamp } }, Handler(screenThread.looper))
                screen = reader
                request.provideSurface(reader.surface, background) { reader.close() }
            }
            try {
                camera = provider.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, preview, use)
            } catch (e: IllegalArgumentException) {
                Log.i(TAG, "$name: refused beside a preview", e)
                provider.unbindAll()
            }
        }
        // Long enough for automatic focus and white balance, which are then left as they are.
        if (camera != null) SystemClock.sleep(2_000)
        return camera
    }

    private fun expose(camera: Camera, shutterNs: Long) {
        val limits = manualLimits(camera.cameraInfo)
        assumeTrue("The exposure cannot be set by hand", limits.hasExposure)
        val exposure = limits.clamp(ManualSettings.Exposure(iso = 1_600, shutterNs = shutterNs))
        val modes = camera.cameraInfo.cameraCharacteristics
        val watcher = FrameWatcher { frame -> frame.exposure?.let { exposures[frame.timestampNs] = it } }
        onMain {
            camera.cameraControl.applyCamera2InteropAsync {
                clearAllCaptureRequestOptions()
                repeatingCaptureCallback = watcher
                setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, exposure.iso)
                setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure.shutterNs)
                setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                if (modes.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.contains(CameraMetadata.NOISE_REDUCTION_MODE_OFF) == true) {
                    setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
                }
                if (modes.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.contains(CameraMetadata.EDGE_MODE_OFF) == true) {
                    setCaptureRequestOption(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                }
            }
        }
    }

    private fun largestYuv() = checkNotNull(
        provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA).cameraCharacteristics
            .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888)?.maxByOrNull { it.width.toLong() * it.height },
    )

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    /** Gives up quietly, because the report shows what is missing. */
    private fun waitFor(condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000
        while (!condition() && SystemClock.uptimeMillis() < end) SystemClock.sleep(20)
    }

    private companion object {
        const val TAG = "BurstSpeedTest"
        const val PICTURES = 8
        val SHUTTERS = listOf(125_000_000L, 250_000_000L)

        fun isNear(a: Long, b: Long) = a in b * 9 / 10..b * 11 / 10
    }
}
