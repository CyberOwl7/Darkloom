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
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.DynamicRange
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CameraMode { PHOTO, VIDEO }

enum class RecordingState { IDLE, RECORDING, PAUSED }

/** What the open camera offers. Controls it lacks are hidden. */
data class CameraFeatures(
    val hasFlash: Boolean = false,
    val canSwitch: Boolean = false,
    val exposureSteps: IntRange = 0..0,
    val stopsPerStep: Float = 0f,
    val manual: ManualLimits = ManualLimits(),
    val qualities: List<Quality> = emptyList(),
    val hasRaw: Boolean = false,
)

/** Runs CameraX and holds the camera screen's state. Use it on the main thread. */
class CameraModel(private val context: Context) {
    private val resolver = context.contentResolver
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val rawFiles = RawFiles(resolver)
    /** Never cancelled, so leaving the app does not lose a RAW photo that is being saved. */
    private val saving = MainScope()

    var mode by mutableStateOf(CameraMode.PHOTO)
        private set
    var facing by mutableStateOf(CameraSelector.LENS_FACING_BACK)
        private set
    var quality by mutableStateOf(Quality.FHD)
        private set
    var flash by mutableStateOf(ImageCapture.FLASH_MODE_AUTO)
        private set
    var torch by mutableStateOf(false)
        private set
    /** Saves the sensor's own data (DNG) beside each JPEG. The JPEG is then an ordinary one, not Ultra HDR. */
    var raw by mutableStateOf(false)
        private set
    var manual by mutableStateOf(ManualSettings())
        private set
    var exposureStep by mutableStateOf(0)
        private set

    var surface by mutableStateOf<SurfaceRequest?>(null)
        private set
    var features by mutableStateOf(CameraFeatures())
        private set
    var zoom by mutableStateOf<ZoomState?>(null)
        private set
    var takingPhoto by mutableStateOf(false)
        private set
    /** The shutter was pressed while the camera was still starting. It takes effect once the camera is open. */
    var shutterWaiting by mutableStateOf(false)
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
    private var lifecycle: CameraLifecycle? = null
    /** Whether the open camera is set up for RAW, which it may lack even if [raw] is on. */
    private var savesRaw = false
    private var failedToStart = false
    private var deviceRotation = Surface.ROTATION_0
    private var exposureWatcher = ExposureWatcher()

    /** Keeps the camera open until cancelled. Start it again when mode, lens, quality or raw changes. */
    suspend fun run(owner: LifecycleOwner) {
        failedToStart = false
        try {
            keepOpen(owner)
            failedToStart = true
        } finally {
            shutterWaiting = false
        }
    }

    /** Returns only if the camera could not start. */
    private suspend fun keepOpen(owner: LifecycleOwner) {
        val provider = try {
            ProcessCameraProvider.awaitInstance(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "The camera could not start"
            return
        }
        val zoomObserver = Observer<ZoomState> { zoom = it }
        val stateObserver = Observer<CameraState> {
            val before = problem
            problem = it.error?.let(::explain)
            if (problem != before) updateNotification()
        }
        val lifecycle = CameraLifecycle(owner.lifecycle)
        this.lifecycle = lifecycle
        try {
            open(provider, lifecycle)
            camera?.cameraInfo?.zoomState?.observe(lifecycle, zoomObserver)
            camera?.cameraInfo?.cameraState?.observe(lifecycle, stateObserver)
            if (shutterWaiting) {
                shutterWaiting = false
                if (mode == CameraMode.PHOTO) takePhoto() else startRecording()
            }
            awaitCancellation()
        } catch (e: CancellationException) {
            // Switching mode or lens ends up here. It is an IllegalStateException too, but not a failure.
            throw e
        } catch (e: IllegalArgumentException) {
            // Some phones offer RAW but cannot run it beside the preview. Turning it off opens the camera again.
            message = if (savesRaw) "This camera cannot save RAW" else "This camera cannot be used"
            if (savesRaw) raw = false
        } catch (e: IllegalStateException) {
            message = "The camera could not start"
        } finally {
            camera?.cameraInfo?.zoomState?.removeObserver(zoomObserver)
            camera?.cameraInfo?.cameraState?.removeObserver(stateObserver)
            problem = null
            recording?.stop()
            provider.unbindAll()
            lifecycle.close()
            this.lifecycle = null
            camera = null
            preview = null
            imageCapture = null
            videoCapture = null
            savesRaw = false
            surface = null
            zoom = null
        }
    }

    private fun explain(error: CameraState.StateError): String = when (error.code) {
        CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> "Another app is using the camera"
        CameraState.ERROR_CAMERA_DISABLED -> "The camera is turned off on this phone"
        CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "Turn off Do Not Disturb to use the camera"
        else -> "The camera stopped working"
    }

    private fun open(provider: ProcessCameraProvider, owner: LifecycleOwner) {
        val hasBack = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
        val hasFront = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
        if (facing == CameraSelector.LENS_FACING_BACK && !hasBack && hasFront) {
            facing = CameraSelector.LENS_FACING_FRONT
        }
        val selector = CameraSelector.Builder().requireLensFacing(facing).build()
        val info = provider.getCameraInfo(selector)
        val videoCapabilities = Recorder.getVideoCapabilities(info)
        val qualities = videoCapabilities.getSupportedQualities(DynamicRange.SDR)

        val formats = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
        val hasRaw = ImageCapture.OUTPUT_FORMAT_RAW_JPEG in formats
        savesRaw = raw && hasRaw && mode == CameraMode.PHOTO

        exposureWatcher = ExposureWatcher()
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
            .apply { setSurfaceProvider { surface = it } }

        val capture: UseCase = when (mode) {
            CameraMode.PHOTO -> {
                ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(shape)
                    .setFlashMode(flash)
                    .setTargetRotation(deviceRotation)
                    .apply {
                        if (savesRaw) {
                            setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                            rawFiles.listen(this)
                        } else if (ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in formats) {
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
                    // The defaults are mono. CameraX falls back by itself on a phone that cannot record this.
                    .setTargetAudioChannelCount(STEREO)
                    .setTargetAudioEncodingBitRate(SOUND_BITS_PER_SECOND)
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
            hasRaw = hasRaw,
        )
        // A new camera starts automatic: another lens has other limits.
        change(ManualSettings())
        exposureStep = 0
        torch = false
    }

    private val isBusy get() = recordingState != RecordingState.IDLE || takingPhoto

    fun switchMode(value: CameraMode) {
        if (!isBusy) mode = value
    }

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

    fun saveRaw(value: Boolean) {
        if (!isBusy) raw = value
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

    fun setExposure(step: Int) {
        exposureStep = step
        camera?.cameraControl?.setExposureCompensationIndex(step)
    }

    fun change(settings: ManualSettings) {
        // An earlier tap to focus would otherwise keep hold of the lens.
        if (settings.focus != null && manual.focus == null) camera?.cameraControl?.cancelFocusAndMetering()
        manual = settings
        updateFlash()
        camera?.cameraControl?.applyManual(settings, exposureWatcher)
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

    private fun pressBeforeOpen() {
        if (failedToStart) message = "The camera could not start" else shutterWaiting = true
    }

    /** The user left before the camera opened, so the press must not take effect when they return. */
    fun forgetPress() {
        shutterWaiting = false
    }

    fun takePhoto() {
        val capture = imageCapture ?: return pressBeforeOpen()
        if (isBusy) return
        if (savesRaw) {
            takeRawPhoto(capture)
            return
        }
        takingPhoto = true
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val target = ImageCapture.OutputFileOptions.Builder(resolver, images, newFile(newName(), "jpg", "image/jpeg")).build()
        capture.takePicture(target, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                takingPhoto = false
                lastSaved = results.savedUri
            }

            override fun onError(exception: ImageCaptureException) {
                takingPhoto = false
                message = "The photo was not saved"
            }
        })
    }

    private fun takeRawPhoto(capture: ImageCapture) {
        val info = camera?.cameraInfo ?: return
        takingPhoto = true
        val name = newName()
        saving.launch {
            val saved = withContext(Dispatchers.IO) {
                rawFiles.take(capture, info) { extension, mimeType -> newFile(name, extension, mimeType) }
            }
            takingPhoto = false
            saved.lastOrNull()?.let { lastSaved = it }
            when (saved.size) {
                0 -> message = "The photo was not saved"
                1 -> message = "Only one of the two files was saved"
            }
        }
    }

    /** Records without sound if the user has not allowed the microphone. */
    @SuppressLint("MissingPermission")
    fun startRecording() {
        val capture = videoCapture ?: return pressBeforeOpen()
        if (isBusy) return
        val target = MediaStoreOutputOptions.Builder(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(newFile(newName(), "mp4", "video/mp4"))
            .build()
        val pending = capture.output.prepareRecording(context, target)
        if (isAllowed(Manifest.permission.RECORD_AUDIO)) pending.withAudioEnabled()
        recordedNs = 0
        recordingState = RecordingState.RECORDING
        recording = pending.start(mainExecutor, ::onRecordEvent)
        updateNotification()
    }

    private fun updateNotification() {
        if (recordingState != RecordingState.IDLE) RecordingService.show(context, this)
    }

    /** Android allows it from now on, until the recording ends. */
    internal fun keepRecordingWhenHidden() {
        if (recordingState != RecordingState.IDLE) lifecycle?.keepOpen = true
    }

    private fun onRecordEvent(event: VideoRecordEvent) {
        recordedNs = event.recordingStats.recordedDurationNanos
        when (event) {
            is VideoRecordEvent.Pause -> {
                recordingState = RecordingState.PAUSED
                updateNotification()
            }
            is VideoRecordEvent.Resume -> {
                recordingState = RecordingState.RECORDING
                updateNotification()
            }
            is VideoRecordEvent.Finalize -> {
                recording = null
                recordingState = RecordingState.IDLE
                lifecycle?.keepOpen = false
                RecordingService.end(context)
                // Closing the app or filling the storage ends a recording early but still saves it.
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
            // A RAW file always has a JPEG beside it, whose small picture is upright.
            files, columns, "${MediaColumns.RELATIVE_PATH} = ? AND ${MediaColumns.MIME_TYPE} IS NOT ?", arrayOf("$FOLDER/", RAW_TYPE),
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

    private fun newFile(name: String, extension: String, mimeType: String) = ContentValues().apply {
        put(MediaColumns.DISPLAY_NAME, "$name.$extension")
        put(MediaColumns.MIME_TYPE, mimeType)
        put(MediaColumns.RELATIVE_PATH, FOLDER)
    }

    private companion object {
        val FOLDER = "${Environment.DIRECTORY_DCIM}/Darkloom"
        const val STEREO = 2
        const val SOUND_BITS_PER_SECOND = 192_000
        val KEPT = setOf(
            VideoRecordEvent.Finalize.ERROR_NONE,
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
        )
    }
}
