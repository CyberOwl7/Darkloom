package app.darkloom.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.os.SystemClock
import android.system.Os
import android.util.Log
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
import androidx.camera.core.NightModeIndicator
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionSessionConfig
import androidx.camera.extensions.ExtensionsManager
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
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import app.darkloom.core.AutoLook
import app.darkloom.core.CameraTuning
import app.darkloom.core.LensMatch
import app.darkloom.core.Look
import app.darkloom.core.NightLight
import app.darkloom.core.Scene
import app.darkloom.engine.LensMatchEffect
import app.darkloom.engine.LivePicture
import app.darkloom.engine.LookPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.log2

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
    val hasRaw: Boolean = false,
    val lenses: List<Lens> = emptyList(),
)

/** The live picture with a look on it. The size is for the phone's natural position. */
internal class LiveView(val look: LookPreview, val width: Int, val height: Int)

/** What a night photo takes over from the open camera. [shownZoom] differs from [zoom] in a close-up. */
private class NightShot(
    val zoom: Float,
    val shownZoom: Float,
    val exposureStep: Int,
    /** In stops, for [exposureStep]. */
    val asked: Float,
    /** Set to merge our own pictures, at full size. Otherwise the phone's night mode takes the photo. */
    val burst: BurstStart?,
    val plan: BurstPlan?,
    val phoneCan: Boolean,
) {
    val isOurs get() = burst != null && plan != null
}

/** Runs CameraX and holds the camera screen's state. Use it on the main thread. */
class CameraModel internal constructor(
    private val context: Context,
    private val tuning: CameraTuning = tuningOfThisPhone(),
    private val chooseLook: (scene: Scene, keepExposure: Boolean, keepWhite: Boolean, iso: Int?) -> Look =
        { scene, keepExposure, keepWhite, iso -> AutoLook.of(scene, keepExposure, keepWhite, iso, tuning) },
) {
    constructor(context: Context) : this(context, tuningOfThisPhone())

    private val resolver = context.contentResolver
    private val settings = context.getSharedPreferences("camera", Context.MODE_PRIVATE)
    internal val guides = GuideSettings(settings)
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val rawFiles = RawFiles(resolver) {
        context.getSystemService(CameraManager::class.java).getCameraCharacteristics(it)
    }
    /** Never cancelled, so leaving the app does not lose a photo that is being saved. */
    private val saving = MainScope()

    var mode by mutableStateOf(CameraMode.PHOTO)
        private set
    var style by mutableStateOf(savedStyle())
        private set
    /** What the phone's volume keys do while the camera is on the screen. */
    var volumeKeys by mutableStateOf(savedVolumeKeys())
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

    /** Looks for codes in the live picture. Set it before the camera opens. */
    var reader: FrameReader? = null
    /** Changing it opens the camera again. RAW needs all the camera can do, so nothing is read beside it. */
    val isReading get() = mode == CameraMode.PHOTO && reader?.isOn == true && !raw

    /** Whether the camera may use night mode for dark photos and another lens up close, by itself. */
    var autoNight by mutableStateOf(settings.getBoolean(AUTO_NIGHT, true))
        private set
    var autoMacro by mutableStateOf(settings.getBoolean(AUTO_MACRO, true))
        private set
    /** Apart from photos, because brightening a dark video costs most of its pictures: about 10 a second are left. */
    var brightVideo by mutableStateOf(settings.getBoolean(BRIGHT_VIDEO, false))
        private set
    private var isDark by mutableStateOf(false)
    private var isClose by mutableStateOf(false)
    /** Whether the closer focusing lens has taken over, at a zoom the user did not choose. */
    private var macroIsOn by mutableStateOf(false)
    /** A night photo is being taken, which can last several seconds. */
    var holdStill by mutableStateOf(false)
        private set
    /** The phone has all it needs for the night photo and is putting it together, so it may move again. */
    var canMove by mutableStateOf(false)
        private set
    /** How far the night photo is, for the ring around the shutter button. */
    internal var wait by mutableStateOf<ShutterWait?>(null)
        private set
    /** A face fills enough of the picture for it to be a portrait. Only known while the holding guide is on. */
    var seesPortrait by mutableStateOf(false)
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
    /** The lens that is taking the picture now. Android may pick another than the zoom suggests, such as up close. */
    var lens by mutableStateOf<Lens?>(null)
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

    /** The screen that has the camera now. The app has one, and another for over the lock screen. */
    internal var screen by mutableStateOf<LifecycleOwner?>(null)
        private set
    private var runner: Job? = null

    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lifecycle: CameraLifecycle? = null
    /** Whether the open camera is set up for RAW, which it may lack even if [raw] is on. */
    private var savesRaw by mutableStateOf(false)
    /** The zoom whose lens takes RAW photos. Changing it opens another lens. */
    var rawZoom by mutableStateOf(1f)
        private set
    /** The lens that was opened by itself, for RAW. Otherwise Android picks the lens. */
    private var ownLens by mutableStateOf<Lens?>(null)
    /** Turns false on a phone that refuses to open one lens by itself. */
    private var canOpenLens by mutableStateOf(true)
    private var look: LookPreview? = null
    private var failedToStart = false
    /** Whether the camera is open and, for a Natural photo, knows how bright to make it. */
    private var isReady = false
    private var deviceRotation = Surface.ROTATION_0
    private var frameWatcher = FrameWatcher { }
    /** Lets a test follow every picture. Called on a camera thread. */
    internal var onFrame: ((FrameReport) -> Unit)? = null
    /** Tells a test what the matching did. Called on the matching's own thread. */
    internal var onHidden: ((String) -> Unit)? = null
    /** Lets a test turn the matching on or off. Otherwise it is on for a camera with several lenses. */
    internal var matchLenses: Boolean? = null
    private var match: LensMatch? = null
    private var matchEffect: LensMatchEffect? = null
    private var glide: ZoomGlide? = null
    private val zooming = MainScope()
    private var gliding: Job? = null
    private var zoomTarget = 1f
    /** What the user set by hand and the lens it was meant for. Another lens gets an ISO to match. */
    private var chosenExposure: ManualSettings.Exposure? = null
    private var chosenLens: Lens? = null
    private var extensions: ExtensionsManager? = null
    /** Whether the phone's own night mode can take photos with the open camera. */
    private var hasNightPhotos by mutableStateOf(false)
    private var nightFailed = false
    /**
     * Merges our own full-size pictures at night instead of using the phone's night mode, where the camera allows
     * it. Off until it gives clearly better photos on real phones.
     */
    internal var mergesOwn = false
    private var burstFailed = false
    /** Lets a test keep the pictures behind a merged photo. */
    internal var keepBurstIn: File? = null
    /** Tells a test which photo was merged here. */
    internal var lastBurst: Uri? = null
    /** Whether the phone's own night mode is what [hasNightPhotos] stands for. */
    private var phoneHasNight = false
    private var merging: Job? = null
    private var lastFrame: FrameReport? = null
    /** What the live picture of an Enhanced photo shows, before its look. Measured on the preview's own thread. */
    @Volatile private var liveScene: Scene? = null
    /** Whether the open camera can brighten videos in the dark. */
    private var canBoost by mutableStateOf(false)
    private var isBoosting = false
    private var nightAdvice = NightModeIndicator.UNKNOWN
    private var nightPress: CompletableDeferred<NightShot>? = null
    private val darkness = SteadyAnswer(onMs = 800, offMs = 1_500)
    private val portrait = SteadyAnswer(onMs = 800, offMs = 2_000)
    private var findsFaces = false
    private val closeness = SteadyAnswer(onMs = 600, offMs = 1_000)
    private var closeUp by mutableStateOf<CloseUp?>(null)
    private var macroSinceMs = 0L
    private var macroNotBeforeMs = 0L
    /** Lets a test turn the light off. */
    internal var pretendDark: Boolean? = null
    private var zoomPace = ZoomGlide.BUTTON
    private var plain: PlainProcessing? = null
    private val lightMeter = LightMeter(
        mainExecutor,
        tuning,
        asked = { exposureStep * features.stopsPerStep },
        // Brightness set by hand must not move, and neither may a photo being taken.
        canChange = { manual.exposure == null && !takingPhoto },
        onChange = { sendSettings() },
    )
    private val developer = PhotoDeveloper(context, FOLDER)

    /** Keeps the camera open until cancelled. Start it again when mode, style, lens, quality, raw, rawZoom or isReading changes. */
    suspend fun run(owner: LifecycleOwner) {
        takeOver(owner)
        saving.launch { developer.saveLeftovers()?.let { lastSaved = it } }
        failedToStart = false
        try {
            var last: NightShot? = null
            while (true) {
                last = keepOpen(owner, last) ?: break
                takeNightPhoto(owner, last)
            }
            failedToStart = true
        } finally {
            shutterWaiting = false
            if (holdStill) endNightPhoto()
        }
    }

    /** Takes the camera from another screen, but only while this one is in front, and never during a photo or recording. */
    private suspend fun takeOver(owner: LifecycleOwner) {
        if (screen !== owner && runner?.isActive == true) {
            combine(snapshotFlow { isBusy }, owner.lifecycle.currentStateFlow) { busy, state ->
                !busy && state == Lifecycle.State.RESUMED
            }.first { it }
        }
        runner?.cancelAndJoin()
        runner = currentCoroutineContext().job
        screen = owner
    }

    /**
     * Returns null if the camera could not start, or the photo to take in night mode, which needs the camera for
     * itself. Call it again afterwards with that photo, to go on with the same zoom and brightness.
     */
    private suspend fun keepOpen(owner: LifecycleOwner, after: NightShot?): NightShot? {
        val provider = try {
            ProcessCameraProvider.awaitInstance(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "The camera could not start"
            return null
        }
        val zoomObserver = Observer<ZoomState> { zoom = it }
        val nightObserver = Observer<Int> { nightAdvice = it }
        val stateObserver = Observer<CameraState> {
            if (it.error?.code == CameraState.ERROR_STREAM_CONFIG && ownLens != null) {
                keepToMainLens()
            } else {
                val before = problem
                problem = it.error?.let(::explain)
                if (problem != before) updateNotification()
            }
        }
        val lifecycle = CameraLifecycle(owner.lifecycle)
        this.lifecycle = lifecycle
        try {
            open(provider, lifecycle)
            if (after != null) {
                darkness.reset(to = true)
                isDark = true
                if (after.exposureStep != 0) setExposure(after.exposureStep)
                camera?.cameraControl?.setZoomRatio(after.shownZoom)
            }
            camera?.cameraInfo?.takeIf { it.isNightModeIndicatorSupported }?.nightModeIndicator?.observe(lifecycle, nightObserver)
            camera?.cameraInfo?.zoomState?.observe(lifecycle, zoomObserver)
            camera?.cameraInfo?.cameraState?.observe(lifecycle, stateObserver)
            lightMeter.awaitFirst()
            val press = CompletableDeferred<NightShot>()
            nightPress = press
            // After the first time the answer is quick, and a press made meanwhile should get a night photo too.
            if (extensions != null) hasNightPhotos = offersNightPhotos(provider)
            isReady = true
            if (shutterWaiting) {
                shutterWaiting = false
                if (mode == CameraMode.PHOTO) takePhoto() else startRecording()
            }
            if (extensions == null) hasNightPhotos = offersNightPhotos(provider)
            return press.await()
        } catch (e: CancellationException) {
            // Switching mode or lens ends up here. It is an IllegalStateException too, but not a failure.
            throw e
        } catch (e: IllegalArgumentException) {
            if (ownLens != null) {
                keepToMainLens()
                return null
            }
            // Some phones offer RAW but cannot run it beside the preview. Turning it off opens the camera again.
            message = if (savesRaw) "This camera cannot save RAW" else "This camera cannot be used"
            if (savesRaw) raw = false
        } catch (e: IllegalStateException) {
            message = "The camera could not start"
        } finally {
            camera?.cameraInfo?.zoomState?.removeObserver(zoomObserver)
            camera?.cameraInfo?.cameraState?.removeObserver(stateObserver)
            camera?.cameraInfo?.nightModeIndicator?.removeObserver(nightObserver)
            nightAdvice = NightModeIndicator.UNKNOWN
            nightPress = null
            hasNightPhotos = false
            canBoost = false
            forgetScene()
            problem = null
            recording?.stop()
            provider.unbindAll()
            gliding?.cancel()
            glide = null
            lens = null
            matchEffect?.close()
            matchEffect = null
            match = null
            look?.close()
            look = null
            lifecycle.close()
            this.lifecycle = null
            camera = null
            preview = null
            imageCapture = null
            videoCapture = null
            savesRaw = false
            ownLens = null
            isReady = false
            lightMeter.stop()
            surface = null
            live = null
            zoom = null
        }
        return null
    }

    /** Asked only once the camera is running, because the answer can take a moment. */
    private suspend fun offersNightPhotos(provider: ProcessCameraProvider): Boolean {
        phoneHasNight = phoneOffersNight(provider)
        return phoneHasNight || canBurst
    }

    private val canBurst get() = mergesOwn && !burstFailed && mode == CameraMode.PHOTO && !savesRaw &&
        camera?.let { BurstStart.isPossible(it.cameraInfo) } == true

    private suspend fun phoneOffersNight(provider: ProcessCameraProvider): Boolean = try {
        if (mode != CameraMode.PHOTO || savesRaw || nightFailed) return false
        val manager = extensions ?: ExtensionsManager.getInstance(context, provider).also { extensions = it }
        manager.isExtensionAvailable(CameraSelector.Builder().requireLensFacing(facing).build(), ExtensionMode.NIGHT)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "No night mode", e)
        false
    }

    /**
     * Takes one night photo, which merges several pictures. The camera has to be closed. If it does not work, an
     * ordinary photo is taken as soon as the camera is open again.
     */
    private suspend fun takeNightPhoto(owner: LifecycleOwner, shot: NightShot) {
        if (shot.burst != null && shot.plan != null) {
            if (takeBurst(owner, shot, shot.burst, shot.plan)) return endNightPhoto()
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) burstFailed = true
            if (shot.phoneCan) startWait(ours = false)
        }
        if (shot.phoneCan) return takeWithPhone(owner, shot)
        endNightPhoto()
        takeOrdinary(owner)
    }

    private fun takeOrdinary(owner: LifecycleOwner) {
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            shutterWaiting = true
        } else {
            message = "The photo was not saved"
        }
    }

    /** Takes our own pictures. Returns once there are enough. They are merged and saved while the camera goes on. */
    private suspend fun takeBurst(owner: LifecycleOwner, shot: NightShot, start: BurstStart, plan: BurstPlan): Boolean {
        merging?.takeIf { it.isActive }?.let {
            // Two at once would not fit in memory.
            canMove = true
            wait = null
            it.join()
            canMove = false
            startWait(ours = true)
        }
        val lifecycle = CameraLifecycle(owner.lifecycle)
        val burst = NightBurst(plan, shot.zoom, keepBurstIn)
        var provider: ProcessCameraProvider? = null
        try {
            provider = ProcessCameraProvider.awaitInstance(context)
            val preview = Preview.Builder().setResolutionSelector(photoShape()).build()
            preview.setSurfaceProvider { surface = it }
            this.preview = preview
            val began = SystemClock.uptimeMillis()
            val selector = CameraSelector.Builder().requireLensFacing(facing).build()
            val info = provider.getCameraInfo(selector)
            val camera = provider.bindToLifecycle(lifecycle, selector, preview, burst.useCase(info, deviceRotation))
            camera.cameraControl.setZoomRatio(shot.zoom)
            camera.cameraControl.applySettings(
                ManualSettings(exposure = plan.exposure, focus = start.focus), plainProcessing(info), 0f, burst.watcher,
                burst = start, boost = plan.boost.takeIf { boosts(info) != null },
            )
            val enhanced = usedStyle == PhotoStyle.ENHANCED
            merging = saving.launch { saveBurst(burst, shot, enhanced) }
            val isEnough = burst.awaitPictures(BURST_LONGEST_MS)
            Log.i(TAG, "Night burst, enough $isEnough, ${SystemClock.uptimeMillis() - began} ms from opening to the last picture")
            if (isEnough) learnNightTimes(ours = true)
            return isEnough
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "No burst", e)
            return false
        } finally {
            burst.end()
            provider?.unbindAll()
            lifecycle.close()
            preview = null
            surface = null
        }
    }

    private suspend fun saveBurst(burst: NightBurst, shot: NightShot, enhanced: Boolean) {
        val file = developer.newFile(newName())
        try {
            val merged = burst.merge(shot.asked, tuning, if (enhanced) tuning.nightEnhancedContrast else tuning.nightNaturalContrast)
            if (merged == null) {
                // Too few pictures, so the photo is taken another way.
                developer.forget(file)
                return
            }
            val look = if (enhanced) { scene: Scene -> chooseLook(scene, shot.exposureStep != 0, false, merged.iso) } else null
            val saved = developer.keep(merged.photo, merged.shot, file, look)
            lastBurst = saved
            if (saved != null) lastSaved = saved else message = "The photo was not saved"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "The burst was not merged", e)
            message = "The photo was not saved"
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "No memory to merge the burst", e)
            burstFailed = true
            message = "The photo was not saved"
        }
    }

    private suspend fun takeWithPhone(owner: LifecycleOwner, shot: NightShot) {
        val lifecycle = CameraLifecycle(owner.lifecycle)
        var provider: ProcessCameraProvider? = null
        var saved = false
        try {
            provider = ProcessCameraProvider.awaitInstance(context)
            val preview = Preview.Builder().setResolutionSelector(photoShape()).build()
            preview.setSurfaceProvider { surface = it }
            this.preview = preview
            val start = SystemClock.uptimeMillis()
            val selector = CameraSelector.Builder().requireLensFacing(facing).build()
            val manager = checkNotNull(extensions)
            fun session(capture: ImageCapture) = ExtensionSessionConfig(ExtensionMode.NIGHT, manager, preview, capture)
            val plain = nightCapture(ultraHdr = false)
            // The night mode has formats and sizes of its own, which can differ from the ordinary camera's.
            val formats = ImageCapture.getImageCaptureCapabilities(provider.getCameraInfo(selector, session(plain))).supportedOutputFormats
            val capture = if (ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in formats) nightCapture(ultraHdr = true) else plain
            val camera = provider.bindToLifecycle(lifecycle, selector, session(capture))
            val zooms = camera.cameraInfo.zoomState.value
            if (zooms != null) camera.cameraControl.setZoomRatio(shot.zoom.coerceIn(zooms.minZoomRatio, zooms.maxZoomRatio))
            if (shot.exposureStep != 0) camera.cameraControl.setExposureCompensationIndex(shot.exposureStep)
            val opened = SystemClock.uptimeMillis()
            // Exposure, colour and focus start again in the new session.
            delay(NIGHT_SETTLE_MS)
            val asked = SystemClock.uptimeMillis()
            saved = withTimeoutOrNull(NIGHT_LONGEST_MS) {
                suspendCancellableCoroutine { waiting -> shoot(capture) { if (waiting.isActive) waiting.resume(it) } }
            } == true
            if (saved) learnNightTimes(ours = false)
            Log.i(
                TAG,
                "Night photo ${capture.resolutionInfo?.resolution}, formats $formats, saved $saved: " +
                    "opened in ${opened - start} ms, settled in ${asked - opened}, taken in ${SystemClock.uptimeMillis() - asked}",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Phone makers write the night mode, so it can fail in ways of its own.
            Log.w(TAG, "Night mode failed", e)
        } finally {
            provider?.unbindAll()
            lifecycle.close()
            preview = null
            surface = null
            endNightPhoto()
        }
        if (saved) return
        // Leaving the app stops it too, which says nothing about the night mode.
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) nightFailed = true
        takeOrdinary(owner)
    }

    private fun nightCapture(ultraHdr: Boolean) = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        .setResolutionSelector(photoShape())
        .setFlashMode(ImageCapture.FLASH_MODE_OFF)
        .setTargetRotation(deviceRotation)
        .apply { if (ultraHdr) setOutputFormat(ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR) }
        .build()

    /** [ours] is a photo merged by us. It keeps a time of its own, and is merged while the camera goes on, so it is all holding still. */
    private fun startWait(ours: Boolean) {
        val usual = NightTimes()
        val times = if (ours) {
            NightTimes(settings.getLong(BURST_HOLD, usual.holdMs), 0)
        } else {
            NightTimes(settings.getLong(NIGHT_HOLD, usual.holdMs), settings.getLong(NIGHT_WORK, usual.workMs))
        }
        wait = ShutterWait(times, SystemClock.uptimeMillis())
    }

    /** The next wait is guessed from this one. */
    private fun learnNightTimes(ours: Boolean) {
        val times = wait?.learn(SystemClock.uptimeMillis()) ?: return
        settings.edit().apply {
            putLong(if (ours) BURST_HOLD else NIGHT_HOLD, times.holdMs)
            if (!ours) putLong(NIGHT_WORK, times.workMs)
        }.apply()
    }

    private fun endNightPhoto() {
        wait = null
        holdStill = false
        canMove = false
        takingPhoto = false
    }

    private fun photoShape() =
        ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()

    /** Opens the camera again, because [rawZoom] changes. */
    private fun keepToMainLens() {
        canOpenLens = false
        rawZoom = 1f
        message = "This phone saves RAW at 1x only"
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

        val lenses = readLenses(context, info)
        // RAW comes from one sensor, and a phone's combined camera always uses its main one.
        ownLens = if (savesRaw && canOpenLens && lenses.size > 1) lensAt(rawZoom, lenses)?.takeIf { it.zoom !in MAIN_VIEW } else null
        frameWatcher = watchLens(lenses)
        plain = if (mode == CameraMode.PHOTO && usedStyle == PhotoStyle.NATURAL) plainProcessing(info) else null
        val look = if (mode == CameraMode.PHOTO && usedStyle == PhotoStyle.ENHANCED) liveLook() else null
        this.look = look
        val shape = if (mode == CameraMode.PHOTO) {
            photoShape()
        } else {
            ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()
        }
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
                ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(shape)
                    .setFlashMode(flash)
                    .setTargetRotation(deviceRotation)
                    .apply {
                        if (savesRaw) {
                            setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
                            rawFiles.listen(this, ownLens?.mainId)
                        } else if (plain?.curve == null && ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in formats) {
                            // The standard curve describes an ordinary photo. What it does to an HDR one is up to the phone.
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
                VideoCapture.Builder(recorder)
                    // Steadying also evens out the small shift in view between two lenses.
                    .apply { if (videoCapabilities.isStabilizationSupported) setVideoStabilizationEnabled(true) }
                    .build()
                    .apply { targetRotation = deviceRotation }
                    .also { videoCapture = it }
            }
        }

        this.preview = preview
        // Screen and recording then share one picture, so a change of lens is hidden in both alike.
        val effect = if (mode == CameraMode.VIDEO && (matchLenses ?: (lenses.sumOf { it.ids.size } > 1))) {
            val match = LensMatch(onHidden = { onHidden?.invoke(it) }) { SystemClock.elapsedRealtimeNanos() - System.nanoTime() }
            this.match = match
            LensMatchEffect(match).also { matchEffect = it }
        } else {
            null
        }
        val lensSelector = ownLens?.let {
            CameraSelector.Builder().requireLensFacing(facing).setPhysicalCameraId(it.mainId).build()
        }
        val use = lensSelector ?: selector
        val uses = UseCaseGroup.Builder().addUseCase(preview).addUseCase(capture)
            .apply { if (effect != null) addEffect(effect) }
            .build()
        val camera = bindWithFrames(provider, owner, use, preview, capture)
            ?: provider.bindToLifecycle(owner, use, uses)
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
            lenses = lenses,
        )
        closeUp = if (savesRaw) null else CloseUp.of(lenses, tuning)
        findsFaces = mode == CameraMode.PHOTO && facing == CameraSelector.LENS_FACING_BACK && canFindFaces(camera.cameraInfo)
        isBoosting = false
        canBoost = mode == CameraMode.VIDEO && camera.cameraInfo.isLowLightBoostSupported
        // A new camera starts automatic: another lens has other limits.
        change(ManualSettings())
        exposureStep = 0
        torch = false
        updateBoost()
    }

    /** Returns null if nobody needs the frames themselves, or the camera cannot deliver them beside everything else. */
    private fun bindWithFrames(
        provider: ProcessCameraProvider, owner: LifecycleOwner, selector: CameraSelector, preview: Preview, capture: UseCase,
    ): Camera? {
        val needsLight = plain?.curve == PlainProcessing.Curve.POINTS
        // The live look makes its own copies, which the camera does not notice.
        val reads = isReading && look == null
        // Brightness matters more than codes, so it is tried once more by itself.
        for (large in listOf(true, false)) {
            if (!(if (large) reads else needsLight)) continue
            val watchers = buildList {
                if (needsLight) add(lightMeter.start())
                if (large) add(readingFrames(::read))
            }
            try {
                return provider.bindToLifecycle(owner, selector, preview, capture, frameWatching(large, watchers))
            } catch (_: IllegalArgumentException) {
                Log.i(TAG, "No frames beside photos, large $large")
                lightMeter.stop()
                provider.unbindAll()
            }
        }
        return null
    }

    private fun read(picture: LivePicture) {
        if (!takingPhoto) reader?.read(picture)
    }

    /** Follows the scene a little at a time, as eyes do, so the picture never jumps. */
    private fun liveLook(): LookPreview {
        // Both functions run on the preview's own thread.
        var look: Look? = null
        return LookPreview(
            look = { look ?: Look.NEUTRAL },
            onSample = { pixels ->
                val scene = Scene.of(pixels)
                liveScene = scene
                val wanted = lookFor(scene)
                look = look?.let { AutoLook.blend(it, wanted, 0.2f) } ?: wanted
            },
            onPicture = if (isReading) ::read else null,
        )
    }

    /** Brightness and white balance set by hand are left as the user set them. */
    private fun lookFor(scene: Scene) =
        chooseLook(scene, manual.exposure != null || exposureStep != 0, manual.whiteBalance != null, frameWatcher.latest?.iso)

    /** RAW is for editing later, so the JPEG beside it is as plain as the phone can make it. */
    val usedStyle get() = if (savesRaw) PhotoStyle.NATURAL else style
    val canPickStyle get() = !savesRaw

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

    fun pickVolumeKeys(value: VolumeKeys) {
        volumeKeys = value
        settings.edit().putString(VOLUME_KEYS, value.name).apply()
    }

    private fun savedVolumeKeys() =
        VolumeKeys.entries.find { it.name == settings.getString(VOLUME_KEYS, null) } ?: VolumeKeys.SHUTTER

    fun switchLens() {
        if (isBusy) return
        rawZoom = 1f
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
        if (isBusy) return
        // Stay near the view on the screen.
        rawZoom = if (value && canOpenLens) zoom?.zoomRatio ?: 1f else 1f
        raw = value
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
        // Android has either the light or the brightening on, so the first must be off before the other starts.
        if (torch) updateBoost { camera?.cameraControl?.enableTorch(torch) }
        else camera?.cameraControl?.enableTorch(false)?.addListener({ updateBoost() }, mainExecutor)
    }

    /**
     * Lets the phone brighten videos in the dark, which it does by taking fewer pictures a second. In good
     * light it changes nothing. [then] runs once it has changed.
     */
    private fun updateBoost(then: () -> Unit = {}) {
        val wanted = canBoost && brightVideo && !torch && manual.exposure == null
        val control = camera?.cameraControl
        if (control == null || wanted == isBoosting) return then()
        isBoosting = wanted
        val change = control.enableLowLightBoostAsync(wanted)
        change.addListener({
            try {
                change.get()
            } catch (e: ExecutionException) {
                Log.w(TAG, "No brighter video", e)
                if (wanted && camera?.cameraControl === control && isBoosting) {
                    isBoosting = false
                    // Another change, such as the light, can cancel it. Only a refusal is final.
                    if (e.cause is IllegalStateException) canBoost = false
                }
            }
            then()
        }, mainExecutor)
    }

    private val canTakeNightPhoto get() =
        hasNightPhotos && manual == ManualSettings() && flash != ImageCapture.FLASH_MODE_ON

    /** What the scene calls for now, if the camera can do it. It is in use if [isAutomatic] says so. */
    val sceneMode: SceneMode? get() = when {
        mode == CameraMode.PHOTO && isDark && canTakeNightPhoto -> SceneMode.NIGHT
        mode == CameraMode.VIDEO && isDark && canBoost && !torch && manual.exposure == null -> SceneMode.NIGHT
        isClose && closeUp != null && manual.focus == null -> SceneMode.MACRO
        else -> null
    }

    /** What the open camera can do by itself, whatever the scene. */
    val sceneModes: List<SceneMode> get() = buildList {
        if (hasNightPhotos || canBoost) add(SceneMode.NIGHT)
        if (closeUp != null) add(SceneMode.MACRO)
    }

    fun isAutomatic(scene: SceneMode) = when {
        scene == SceneMode.MACRO -> autoMacro
        mode == CameraMode.VIDEO -> brightVideo
        else -> autoNight
    }

    fun setAutomatic(scene: SceneMode, on: Boolean) {
        if (takingPhoto) return
        when (scene) {
            SceneMode.NIGHT -> if (mode == CameraMode.VIDEO) {
                brightVideo = on
                settings.edit().putBoolean(BRIGHT_VIDEO, on).apply()
                updateBoost()
            } else {
                autoNight = on
                settings.edit().putBoolean(AUTO_NIGHT, on).apply()
            }
            SceneMode.MACRO -> {
                autoMacro = on
                settings.edit().putBoolean(AUTO_MACRO, on).apply()
                macroNotBeforeMs = 0
                followMacro()
            }
        }
    }

    /** Called a few times a second with what the camera just did. */
    private fun watchScene(frame: FrameReport) {
        val camera = camera ?: return
        lastFrame = frame
        val now = SystemClock.uptimeMillis()
        val dark = when {
            // Set by hand, the exposure says nothing about the scene.
            manual.exposure != null -> null
            nightAdvice == NightModeIndicator.UNKNOWN -> {
                val aperture = lens?.aperture
                if (frame.exposure != null && aperture != null) looksDark(sceneLight(frame.exposure, aperture), tuning) else null
            }
            else -> nightAdvice == NightModeIndicator.RECOMMENDED
        }
        isDark = pretendDark ?: darkness.update(dark, now)
        val zoomRatio = camera.cameraInfo.zoomState.value?.zoomRatio ?: 1f
        isClose = closeness.update(closeUp?.isClose(lens, frame.focus, zoomRatio, macroIsOn), now)
        // A face in the background does not make a portrait.
        seesPortrait = portrait.update(findsFaces && guides.holding && faceShare(frame.result, camera.cameraInfo) > PORTRAIT_FACE, now)
        followMacro()
    }

    /** Shows the small phone that helps to hold the real one. */
    fun showHoldingGuide(on: Boolean) {
        guides.holding = on
        sendSettings()
    }

    /** Hands close-ups to the lens that can focus on them, and takes them back. */
    private fun followMacro() {
        val closeUp = closeUp ?: return
        // So near, two lenses see things from visibly different places, so the lens stays during a recording.
        if (isBusy) return
        val now = SystemClock.uptimeMillis()
        if (macroIsOn) {
            val isStuck = lens != closeUp.to && now - macroSinceMs > LENS_CHANGE_MS
            if (isClose && autoMacro && manual.focus == null && !isStuck) return
            macroIsOn = false
            // A close-up that ends at once was probably a mistake, such as a blank wall. Do not keep trying.
            macroNotBeforeMs = now + if (now - macroSinceMs < 3_000) 10_000 else 1_000
            if (isStuck) this.closeUp = null
            glideTo(closeUp.from.zoom, ZoomGlide.BUTTON)
        } else if (isClose && autoMacro && !isDark && manual.focus == null && now >= macroNotBeforeMs && gliding?.isActive != true) {
            macroIsOn = true
            macroSinceMs = now
            glideTo(closeUp.zoom, ZoomGlide.BUTTON)
        }
    }

    private fun forgetScene() {
        lastFrame = null
        liveScene = null
        darkness.reset()
        closeness.reset()
        portrait.reset()
        seesPortrait = false
        isDark = false
        isClose = false
        macroIsOn = false
        macroNotBeforeMs = 0
        closeUp = null
    }

    /** Zoom steps to offer as buttons. RAW has one for each lens, because its photos cannot be enlarged. */
    val zoomSteps: List<Float> get() {
        val range = zoom ?: return emptyList()
        return when {
            !savesRaw -> zoomSteps(range.minZoomRatio, range.maxZoomRatio, features.lenses)
            canOpenLens && features.lenses.size > 1 -> features.lenses.map { it.zoom }
            else -> listOf(1f)
        }
    }

    /** The zoom to show, where 1 is the phone's standard view. A lens opened by itself calls its own view 1. */
    val shownZoom: Float get() {
        val closeUp = closeUp
        if (macroIsOn && closeUp != null) return closeUp.from.zoom
        return ownLens?.zoom ?: zoom?.zoomRatio ?: 1f
    }

    /** Zooms there smoothly, so that the picture does not jump when another lens takes over. */
    fun zoomTo(ratio: Float) =
        userZooms(ratio, if (recordingState == RecordingState.IDLE) ZoomGlide.BUTTON else ZoomGlide.BUTTON_RECORDING)

    /** Keeps up with two fingers. */
    fun pinchTo(ratio: Float) =
        userZooms(ratio, if (recordingState == RecordingState.IDLE) ZoomGlide.PINCH else ZoomGlide.PINCH_RECORDING)

    private fun userZooms(ratio: Float, pace: Float) {
        if (macroIsOn) {
            // That is the view already on the screen.
            if (closeUp?.zooms?.contains(ratio) == true) return
            macroIsOn = false
            macroNotBeforeMs = SystemClock.uptimeMillis() + 1_000
        }
        glideTo(ratio, pace)
    }

    /** A press of a zoom key, or one of the many that Android reports while it is [held]. */
    fun zoomStep(closer: Boolean, held: Boolean) {
        if (savesRaw) {
            // Each step opens another lens, so holding the key must not run through them.
            if (held) return
            val now = shownZoom
            val next = if (closer) zoomSteps.firstOrNull { it > now + 0.01f } else zoomSteps.lastOrNull { it < now - 0.01f }
            next?.let(::zoomTo)
            return
        }
        val from = if (gliding?.isActive == true) zoomTarget else shownZoom
        val step = if (held) 1.05f else 1.2f
        pinchTo(if (closer) from * step else from / step)
    }

    private fun glideTo(ratio: Float, pace: Float) {
        // The camera may still be opening for RAW.
        if (raw && mode == CameraMode.PHOTO && features.hasRaw) {
            if (pace == ZoomGlide.BUTTON && !isBusy) rawZoom = ratio
            return
        }
        val range = zoom ?: return
        zoomTarget = ratio.coerceIn(range.minZoomRatio, range.maxZoomRatio)
        zoomPace = pace
        lens?.let { match?.isNearChange = mayChangeLens(range.zoomRatio, zoomTarget, it, features.lenses) }
        if (gliding?.isActive == true) return
        val glide = glide ?: ZoomGlide(range.zoomRatio).also { glide = it }
        gliding = zooming.launch {
            var last = SystemClock.uptimeMillis()
            do {
                // More often than the camera takes pictures, so that each one gets a zoom of its own.
                delay(12)
                val now = SystemClock.uptimeMillis()
                val isMoving = glide.move(zoomTarget, zoomPace, (now - last) / 1000f)
                last = now
                match?.zoomSpeed = glide.speed
                camera?.cameraControl?.setZoomRatio(glide.ratio.coerceIn(range.minZoomRatio, range.maxZoomRatio))
            } while (isMoving)
            match?.isNearChange = false
            match?.zoomSpeed = 0f
        }
    }

    private fun watchLens(lenses: List<Lens>): FrameWatcher {
        lens = ownLens ?: lenses.singleOrNull()
        var lastId = ownLens?.mainId
        var newestId = ownLens?.mainId
        var newestNs = 0L
        var watchedNs = 0L
        val onLens = { id: String, timestampNs: Long ->
            // Early news of one picture can come before the full report of the one before.
            if (timestampNs > newestNs) {
                newestNs = timestampNs
                if (newestId != null && id != newestId) {
                    val old = lenses.find { newestId in it.ids }
                    val new = lenses.find { id in it.ids }
                    // Exposure set by hand stays as it is for the first pictures, so only the lens makes a difference.
                    val stops = if (manual.exposure != null && old != null && new != null) 2 * log2(old.aperture / new.aperture) else null
                    match?.lensChanged(timestampNs, stops)
                }
                newestId = id
            }
        }
        return FrameWatcher(ownLens?.mainId, onLens) { frame ->
            onFrame?.invoke(frame)
            if (frame.timestampNs - watchedNs >= SCENE_EVERY_NS) {
                watchedNs = frame.timestampNs
                mainExecutor.execute { watchScene(frame) }
            }
            if (frame.cameraId != null && frame.cameraId != lastId) {
                lastId = frame.cameraId
                mainExecutor.execute {
                    lens = lenses.find { frame.cameraId in it.ids } ?: lens
                    keepManualLight(frame)
                }
            }
        }
    }

    /** Lenses let in different amounts of light, so the same exposure by hand would turn darker or brighter. */
    private fun keepManualLight(frame: FrameReport) {
        val chosen = chosenExposure ?: return
        val from = chosenLens ?: return
        val to = lens ?: return
        val wanted = features.manual.sameLight(chosen, from, to)
        val used = frame.exposure ?: return
        // Some phones may adjust it themselves, and a difference this small cannot be seen.
        if (abs(log2(wanted.iso / used.iso.toFloat())) < 0.1f) return
        send(manual.copy(exposure = wanted))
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
        lightMeter.exposureChanges()
        camera?.cameraControl?.setExposureCompensationIndex(step)
    }

    fun change(settings: ManualSettings) {
        if (settings.exposure != manual.exposure) {
            chosenExposure = settings.exposure
            chosenLens = lens
        }
        send(settings)
    }

    private fun send(settings: ManualSettings) {
        // An earlier tap to focus would otherwise keep hold of the lens.
        if (settings.focus != null && manual.focus == null) camera?.cameraControl?.cancelFocusAndMetering()
        if (settings.exposure == null && manual.exposure != null) lightMeter.exposureChanges()
        manual = settings
        updateFlash()
        updateBoost()
        sendSettings()
    }

    private fun sendSettings() {
        camera?.cameraControl?.applySettings(manual, plain, lightMeter.brightening, frameWatcher, findsFaces && guides.holding)
    }

    /** Freezes what automatic exposure is doing now, ready to adjust by hand. */
    fun startManualExposure() {
        val start = frameWatcher.latest ?: ManualSettings.Exposure(iso = 200, shutterNs = 16_666_667)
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
        val capture = imageCapture
        if (capture == null || !isReady) return pressBeforeOpen()
        if (isBusy) return
        if (savesRaw) {
            takeRawPhoto(capture)
            return
        }
        takingPhoto = true
        val press = nightPress
        Log.i(
            TAG,
            "Photo: night mode on $autoNight, offered $hasNightPhotos, dark $isDark, phone's advice $nightAdvice, " +
                "flash $flash, by hand ${manual != ManualSettings()}, exposure ${frameWatcher.latest}",
        )
        if (autoNight && isDark && canTakeNightPhoto && press != null) {
            holdStill = true
            val shot = nightShot()
            startWait(shot.isOurs)
            press.complete(shot)
            return
        }
        shoot(capture) { saved ->
            takingPhoto = false
            if (!saved) message = "The photo was not saved"
        }
    }

    private fun nightShot(): NightShot {
        val ratio = zoom?.zoomRatio ?: 1f
        val start = if (canBurst) camera?.let { BurstStart.of(lastFrame, it.cameraInfo) } else null
        val asked = exposureStep * features.stopsPerStep
        // Automatic exposure stops at a limit made for a smooth live picture, so the picture itself says what is missing.
        val seen = lightMeter.nightStops ?: liveScene?.let { NightLight.stops(it, asked, tuning) }
        val stops = (seen ?: 0f).coerceIn(0f, MOST_NIGHT_STOPS)
        val boosts = camera?.let { boosts(it.cameraInfo) } ?: 100..100
        Log.i(TAG, "Night photo needs $seen stops more than ${start?.light} (ISO times seconds)")
        return NightShot(
            zoom = ratio,
            shownZoom = shownZoom,
            exposureStep = exposureStep,
            asked = asked,
            burst = start,
            plan = start?.let { BurstPlan.of(it.light, stops, ratio, features.manual, boosts) },
            phoneCan = phoneHasNight,
        )
    }

    /** Takes one photo in the chosen style. [onEnd] hears whether the camera delivered it. */
    private fun shoot(capture: ImageCapture, onEnd: (Boolean) -> Unit) {
        val name = newName()
        val enhanced = if (usedStyle == PhotoStyle.ENHANCED) developer.newFile(name) else null
        val keepExposure = manual.exposure != null || exposureStep != 0
        val keepWhite = manual.whiteBalance != null
        val iso = frameWatcher.latest?.iso
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val target = if (enhanced != null) {
            ImageCapture.OutputFileOptions.Builder(enhanced).build()
        } else {
            ImageCapture.OutputFileOptions.Builder(resolver, images, newFile(name, "jpg", "image/jpeg")).build()
        }
        capture.takePicture(target, mainExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                onEnd(true)
                if (enhanced == null) {
                    val uri = results.savedUri
                    saving.launch {
                        if (uri != null) withContext(Dispatchers.IO) { trim(uri) }
                        lastSaved = uri
                    }
                    return
                }
                // The next photo can be taken meanwhile.
                saving.launch {
                    val developed = developer.develop(enhanced) { chooseLook(it, keepExposure, keepWhite, iso) }
                    if (developed != null) lastSaved = developed else message = "The photo was not saved"
                }
            }

            // Only a night photo reports this, and not on every phone.
            override fun onCaptureProcessProgressed(progress: Int) {
                if (holdStill && !canMove) {
                    canMove = true
                    wait?.mayMove(SystemClock.uptimeMillis())
                    Log.i(TAG, "The phone may move, $progress% done")
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.w(TAG, "No photo", exception)
                onEnd(false)
            }
        })
    }

    /** A photo that cannot be trimmed is still a good photo. */
    private fun trim(photo: Uri) {
        try {
            resolver.openFileDescriptor(photo, "rw")?.use { file ->
                // Not closed here, because that would close the file before it is cut.
                endOfPaddedJpeg(FileInputStream(file.fileDescriptor).channel)?.let { Os.ftruncate(file.fileDescriptor, it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "The photo keeps its empty space", e)
        }
    }

    private fun takeRawPhoto(capture: ImageCapture) {
        val info = camera?.cameraInfo ?: return
        val lensId = ownLens?.mainId
        takingPhoto = true
        val name = newName()
        saving.launch {
            val saved = withContext(Dispatchers.IO) {
                rawFiles.take(capture, info, lensId) { extension, mimeType -> newFile(name, extension, mimeType) }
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
                // Closing the app or filling the storage ends a recording early but still saves it.
                val saved = event.outputResults.outputUri.takeIf { it != Uri.EMPTY && event.error in KEPT }
                if (saved != null) lastSaved = saved
                message = when {
                    saved == null -> "The video was not saved"
                    event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE ->
                        "Recording stopped because storage is full"
                    else -> message
                }
                recordingState = RecordingState.IDLE
                lifecycle?.keepOpen = false
                RecordingService.end(context)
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
        const val TAG = "CameraModel"
        const val STYLE = "style"
        const val VOLUME_KEYS = "volumeKeys"
        const val AUTO_NIGHT = "autoNight"
        const val AUTO_MACRO = "autoMacro"
        const val BRIGHT_VIDEO = "brightVideo"
        const val NIGHT_HOLD = "nightHoldMs"
        const val NIGHT_WORK = "nightWorkMs"
        const val BURST_HOLD = "burstHoldMs"
        /** A head and shoulders fill about a quarter of the picture's width, a whole person less than a tenth. */
        const val PORTRAIT_FACE = 0.14f
        const val SCENE_EVERY_NS = 150_000_000L
        const val LENS_CHANGE_MS = 1_500L
        const val NIGHT_SETTLE_MS = 700L
        const val NIGHT_LONGEST_MS = 20_000L
        const val BURST_LONGEST_MS = 6_000L
        const val MOST_NIGHT_STOPS = 4f
        /** What the camera shows without opening a lens by itself. */
        val MAIN_VIEW = 0.95f..1.05f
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
