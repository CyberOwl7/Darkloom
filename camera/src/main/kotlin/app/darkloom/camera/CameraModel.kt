package app.darkloom.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import app.darkloom.core.AutoLook
import app.darkloom.core.Look
import app.darkloom.core.Scene
import app.darkloom.engine.LookPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CameraMode { PHOTO, VIDEO }

/** How photos are processed. */
enum class PhotoStyle {
    /** As close to the scene as the phone allows: no added contrast, colour or sharpening. */
    NATURAL,

    /** The phone's best processing, then [AutoLook] fits brightness and colour to the scene. */
    ENHANCED,
}

enum class RecordingState { IDLE, RECORDING, PAUSED }

/** What the open camera offers. Controls it lacks are hidden. */
data class CameraFeatures(
    val hasFlash: Boolean = false,
    val canSwitch: Boolean = false,
    val exposureSteps: IntRange = 0..0,
    val stopsPerStep: Float = 0f,
    val manual: ManualLimits = ManualLimits(),
    val qualities: List<Quality> = emptyList(),
)

/** The live picture with a look on it. The size is for the phone's natural position. */
internal class LiveView(val look: LookPreview, val width: Int, val height: Int)

/** Runs CameraX and holds the camera screen's state. Use it on the main thread. */
class CameraModel internal constructor(
    private val context: Context,
    private val chooseLook: (scene: Scene, keepExposure: Boolean, keepWhite: Boolean) -> Look,
) {
    constructor(context: Context) : this(context, AutoLook::of)

    private val resolver = context.contentResolver
    private val settings = context.getSharedPreferences("camera", Context.MODE_PRIVATE)
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    var mode by mutableStateOf(CameraMode.PHOTO)
        private set
    var style by mutableStateOf(savedStyle())
        private set
    var facing by mutableStateOf(CameraSelector.LENS_FACING_BACK)
        private set
    var quality by mutableStateOf(Quality.FHD)
        private set
    var flash by mutableStateOf(ImageCapture.FLASH_MODE_AUTO)
        private set
    var torch by mutableStateOf(false)
        private set
    var manual by mutableStateOf(ManualSettings())
        private set
    var exposureStep by mutableStateOf(0)
        private set

    var surface by mutableStateOf<SurfaceRequest?>(null)
        private set
    /** Set when [surface] is already taken and the screen has to show this instead. */
    internal var live by mutableStateOf<LiveView?>(null)
        private set
    var features by mutableStateOf(CameraFeatures())
        private set
    var zoom by mutableStateOf<ZoomState?>(null)
        private set
    var takingPhoto by mutableStateOf(false)
        private set
    var recordingState by mutableStateOf(RecordingState.IDLE)
        private set
    var recordedNs by mutableLongStateOf(0L)
        private set
    /** Set after each capture so the screen refreshes the small picture that opens the gallery. */
    var lastSaved by mutableStateOf<Uri?>(null)
        private set
    var lastCapture by mutableStateOf<Bitmap?>(null)
        private set
    /** Something that just happened. The screen clears it after a moment. */
    var message by mutableStateOf<String?>(null)

    /** Why there is no picture. It stays until the camera works again. */
    var problem by mutableStateOf<String?>(null)
        private set

    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var deviceRotation = Surface.ROTATION_0
    private var exposureWatcher = ExposureWatcher()
    private var plain: PlainProcessing? = null
    private val developer = PhotoDeveloper(context, FOLDER)
    private val developing = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Keeps the camera open until cancelled. Start it again when mode, style, lens or quality changes. */
    suspend fun run(owner: LifecycleOwner) {
        developing.launch { developer.saveLeftovers()?.let { lastSaved = it } }
        val provider = try {
            ProcessCameraProvider.awaitInstance(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "The camera could not start"
            return
        }
        val look = if (mode == CameraMode.PHOTO && style == PhotoStyle.ENHANCED) liveLook() else null
        val zoomObserver = Observer<ZoomState> { zoom = it }
        val stateObserver = Observer<CameraState> { problem = it.error?.let(::explain) }
        try {
            open(provider, owner, look)
            camera?.cameraInfo?.zoomState?.observe(owner, zoomObserver)
            camera?.cameraInfo?.cameraState?.observe(owner, stateObserver)
            awaitCancellation()
        } catch (e: CancellationException) {
            // Switching mode or lens ends up here. It is an IllegalStateException too, but not a failure.
            throw e
        } catch (e: IllegalArgumentException) {
            message = "This camera cannot be used"
        } catch (e: IllegalStateException) {
            message = "The camera could not start"
        } finally {
            camera?.cameraInfo?.zoomState?.removeObserver(zoomObserver)
            camera?.cameraInfo?.cameraState?.removeObserver(stateObserver)
            problem = null
            recording?.stop()
            provider.unbindAll()
            look?.close()
            camera = null
            preview = null
            imageCapture = null
            videoCapture = null
            surface = null
            live = null
            zoom = null
        }
    }

    private fun explain(error: CameraState.StateError): String = when (error.code) {
        CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> "Another app is using the camera"
        CameraState.ERROR_CAMERA_DISABLED -> "The camera is turned off on this phone"
        CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "Turn off Do Not Disturb to use the camera"
        else -> "The camera stopped working"
    }

    private fun open(provider: ProcessCameraProvider, owner: LifecycleOwner, look: LookPreview?) {
        val hasBack = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
        val hasFront = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
        if (facing == CameraSelector.LENS_FACING_BACK && !hasBack && hasFront) {
            facing = CameraSelector.LENS_FACING_FRONT
        }
        val selector = CameraSelector.Builder().requireLensFacing(facing).build()
        val info = provider.getCameraInfo(selector)
        val videoCapabilities = Recorder.getVideoCapabilities(info)
        val qualities = videoCapabilities.getSupportedQualities(DynamicRange.SDR)

        exposureWatcher = ExposureWatcher()
        plain = if (mode == CameraMode.PHOTO && style == PhotoStyle.NATURAL) plainProcessing(info) else null
        val shape = ResolutionSelector.Builder().setAspectRatioStrategy(
            if (mode == CameraMode.PHOTO) {
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            } else {
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            },
        ).build()
        val preview = Preview.Builder()
            .setResolutionSelector(shape)
            .build()
            .apply {
                setSurfaceProvider { request ->
                    live = look?.let {
                        it.onSurfaceRequested(request)
                        val size = request.resolution
                        val onItsSide = info.sensorRotationDegrees % 180 != 0
                        if (onItsSide) LiveView(it, size.height, size.width) else LiveView(it, size.width, size.height)
                    }
                    surface = request
                }
            }

        val capture: UseCase = when (mode) {
            CameraMode.PHOTO -> {
                val formats = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
                ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(shape)
                    .setFlashMode(flash)
                    .setTargetRotation(deviceRotation)
                    .apply {
                        // The standard curve describes an ordinary photo. What it does to an HDR one is up to the phone.
                        if (plain?.curve == null && ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in formats) {
                            setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR)
                        }
                    }
                    .build()
                    .also { imageCapture = it }
            }
            CameraMode.VIDEO -> {
                val recorder = Recorder.Builder()
                    // With AMR sound, which some devices prefer, the sound falls behind after a pause.
                    .setAudioMimeType(MediaFormat.MIMETYPE_AUDIO_AAC)
                    .setAspectRatio(AspectRatio.RATIO_16_9)
                    .setQualitySelector(
                        QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality)),
                    )
                    .build()
                VideoCapture.withOutput(recorder)
                    .apply { targetRotation = deviceRotation }
                    .also { videoCapture = it }
            }
        }

        this.preview = preview
        val camera = provider.bindToLifecycle(owner, selector, preview, capture)
        this.camera = camera
        val exposure = camera.cameraInfo.exposureState
        features = CameraFeatures(
            hasFlash = camera.cameraInfo.hasFlashUnit(),
            canSwitch = hasBack && hasFront,
            exposureSteps = if (exposure.isExposureCompensationSupported) {
                exposure.exposureCompensationRange.let { it.lower..it.upper }
            } else {
                0..0
            },
            stopsPerStep = exposure.exposureCompensationStep.toFloat(),
            manual = manualLimits(camera.cameraInfo),
            qualities = qualities,
        )
        // A new camera starts automatic: another lens has other limits.
        change(ManualSettings())
        exposureStep = 0
        torch = false
    }

    /** Follows the scene a little at a time, as eyes do, so the picture never jumps. */
    private fun liveLook(): LookPreview {
        // Both functions run on the preview's own thread.
        var look: Look? = null
        return LookPreview(
            look = { look ?: Look.NEUTRAL },
            onSample = { pixels ->
                val wanted = lookFor(Scene.of(pixels))
                look = look?.let { AutoLook.blend(it, wanted, 0.2f) } ?: wanted
            },
        )
    }

    /** Brightness and white balance set by hand are left as the user set them. */
    private fun lookFor(scene: Scene) =
        chooseLook(scene, manual.exposure != null || exposureStep != 0, manual.whiteBalance != null)

    private val isBusy get() = recordingState != RecordingState.IDLE || takingPhoto

    fun switchMode(value: CameraMode) {
        if (!isBusy) mode = value
    }

    fun pickStyle(value: PhotoStyle) {
        if (isBusy) return
        style = value
        settings.edit().putString(STYLE, value.name).apply()
    }

    private fun savedStyle() =
        PhotoStyle.entries.find { it.name == settings.getString(STYLE, null) } ?: PhotoStyle.NATURAL

    fun switchLens() {
        if (isBusy) return
        facing = if (facing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
    }

    fun pickQuality(value: Quality) {
        if (!isBusy) quality = value
    }

    fun nextFlash() {
        flash = when (flash) {
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
            else -> ImageCapture.FLASH_MODE_AUTO
        }
        updateFlash()
    }

    /** Flash depends on automatic exposure, so manual exposure turns it off without forgetting the choice. */
    private fun updateFlash() {
        imageCapture?.flashMode = if (manual.exposure == null) flash else ImageCapture.FLASH_MODE_OFF
    }

    fun toggleTorch() {
        torch = !torch
        camera?.cameraControl?.enableTorch(torch)
    }

    fun zoomTo(ratio: Float) {
        camera?.cameraControl?.setZoomRatio(ratio)
    }

    /** The place is in pixels of the picture on [display], which is [width] by [height]. */
    internal fun focusAt(x: Float, y: Float, width: Float, height: Float, display: Display) {
        val camera = camera ?: return
        val point = DisplayOrientedMeteringPointFactory(display, camera.cameraInfo, width, height).createPoint(x, y)
        // CameraX goes back to automatic focus after five seconds.
        camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
    }

    fun setExposure(step: Int) {
        exposureStep = step
        camera?.cameraControl?.setExposureCompensationIndex(step)
    }

    fun change(settings: ManualSettings) {
        // An earlier tap to focus would otherwise keep hold of the lens.
        if (settings.focus != null && manual.focus == null) camera?.cameraControl?.cancelFocusAndMetering()
        manual = settings
        updateFlash()
        camera?.cameraControl?.applySettings(settings, plain, exposureWatcher)
    }

    /** Freezes what automatic exposure is doing now, ready to adjust by hand. */
    fun startManualExposure() {
        val start = exposureWatcher.latest ?: ManualSettings.Exposure(iso = 200, shutterNs = 16_666_667)
        change(manual.copy(exposure = features.manual.clamp(start)))
    }

    /** The screen may stay upright while the phone turns, so photos and videos follow the phone. */
    fun rotate(rotation: Int) {
        deviceRotation = rotation
        imageCapture?.targetRotation = rotation
        if (recordingState == RecordingState.IDLE) videoCapture?.targetRotation = rotation
    }

    fun rotateDisplay(rotation: Int) {
        preview?.targetRotation = rotation
    }

    fun takePhoto() {
        val capture = imageCapture ?: return
        if (isBusy) return
        takingPhoto = true
        val enhanced = if (style == PhotoStyle.ENHANCED) developer.newFile(newName()) else null
        val keepExposure = manual.exposure != null || exposureStep != 0
        val keepWhite = manual.whiteBalance != null
        val target = if (enhanced != null) {
            ImageCapture.OutputFileOptions.Builder(enhanced)
        } else {
            ImageCapture.OutputFileOptions.Builder(
                resolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, newFile("jpg", "image/jpeg"),
            )
        }.build()
        capture.takePicture(target, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                takingPhoto = false
                if (enhanced == null) {
                    lastSaved = results.savedUri
                    return
                }
                // The next photo can be taken meanwhile.
                developing.launch {
                    val saved = developer.develop(enhanced) { chooseLook(it, keepExposure, keepWhite) }
                    if (saved != null) lastSaved = saved else message = "The photo was not saved"
                }
            }

            override fun onError(exception: ImageCaptureException) {
                takingPhoto = false
                message = "The photo was not saved"
            }
        })
    }

    /** Records without sound if the user has not allowed the microphone. */
    @SuppressLint("MissingPermission")
    fun startRecording() {
        val capture = videoCapture ?: return
        if (isBusy) return
        val target = MediaStoreOutputOptions.Builder(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(newFile("mp4", "video/mp4"))
            .build()
        val pending = capture.output.prepareRecording(context, target)
        if (isAllowed(Manifest.permission.RECORD_AUDIO)) pending.withAudioEnabled()
        recordedNs = 0
        recordingState = RecordingState.RECORDING
        recording = pending.start(mainExecutor, ::onRecordEvent)
    }

    private fun onRecordEvent(event: VideoRecordEvent) {
        recordedNs = event.recordingStats.recordedDurationNanos
        when (event) {
            is VideoRecordEvent.Pause -> recordingState = RecordingState.PAUSED
            is VideoRecordEvent.Resume -> recordingState = RecordingState.RECORDING
            is VideoRecordEvent.Finalize -> {
                recording = null
                recordingState = RecordingState.IDLE
                // Leaving the app or filling the storage ends a recording early but still saves it.
                val saved = event.outputResults.outputUri.takeIf { it != Uri.EMPTY && event.error in KEPT }
                if (saved != null) lastSaved = saved
                message = when {
                    saved == null -> "The video was not saved"
                    event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE ->
                        "Recording stopped because storage is full"
                    else -> message
                }
            }
        }
    }

    fun togglePause() {
        if (recordingState == RecordingState.PAUSED) recording?.resume() else recording?.pause()
    }

    fun stopRecording() {
        recording?.stop()
    }

    fun isAllowed(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Always asks for the newest one, because the last photo taken may since have been trashed. */
    suspend fun loadLastCapture() {
        lastCapture = withContext(Dispatchers.IO) {
            newestOwnCapture()?.let {
                try {
                    resolver.loadThumbnail(it, Size(192, 192), null)
                } catch (_: IOException) {
                    null
                }
            }
        }
    }

    private fun newestOwnCapture(): Uri? {
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val columns = arrayOf(MediaColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE)
        return resolver.query(
            files, columns, "${MediaColumns.RELATIVE_PATH} = ?", arrayOf("$FOLDER/"),
            "${MediaColumns.DATE_ADDED} DESC, ${MediaColumns._ID} DESC",
        )?.use {
            if (!it.moveToFirst()) return@use null
            val isVideo = it.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            ContentUris.withAppendedId(
                if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                },
                it.getLong(0),
            )
        }
    }

    private fun newName() = "Darkloom_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    private fun newFile(extension: String, mimeType: String) = ContentValues().apply {
        put(MediaColumns.DISPLAY_NAME, "${newName()}.$extension")
        put(MediaColumns.MIME_TYPE, mimeType)
        put(MediaColumns.RELATIVE_PATH, FOLDER)
    }

    private companion object {
        const val STYLE = "style"
        val FOLDER = "${Environment.DIRECTORY_DCIM}/Darkloom"
        val KEPT = setOf(
            VideoRecordEvent.Finalize.ERROR_NONE,
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
        )
    }
}
