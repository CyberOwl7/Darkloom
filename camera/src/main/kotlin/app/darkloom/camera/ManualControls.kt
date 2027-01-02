package app.darkloom.camera

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.TonemapCurve
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import app.darkloom.core.LookMath
import kotlin.math.pow

/** Reaches past CameraX to Camera2, for controls CameraX does not have. */

/** White balance choices worth showing, with their names. */
internal val WHITE_BALANCES = listOf(
    CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT to "Daylight",
    CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Cloudy",
    CameraMetadata.CONTROL_AWB_MODE_SHADE to "Shade",
    CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT to "Bulb",
    CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT to "Fluorescent",
)

internal fun manualLimits(info: CameraInfo): ManualLimits {
    val camera = info.cameraCharacteristics
    val awb = camera.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
        ?.toSet().orEmpty()
    val whiteBalances = WHITE_BALANCES.map { it.first }.filter { it in awb }
    val sensorIsManual = camera
        .get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
    if (!sensorIsManual) return ManualLimits(whiteBalances = whiteBalances)
    return ManualLimits(
        iso = camera.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            ?.let { it.lower..it.upper },
        shutterNs = camera.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            ?.let { it.lower..minOf(it.upper, LONGEST_SHUTTER_NS) },
        closestFocus = camera
            .get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
            ?.takeIf { it > 0f },
        whiteBalances = whiteBalances,
    )
}

/**
 * What the phone's own processing can be asked to leave out. A standard curve switches off the
 * maker's extra contrast and colour, which is where one phone's photos differ most from the scene.
 * Noise reduction is only switched off for a burst, because grain is no truer to the scene than its absence.
 */
internal data class PlainProcessing(
    val curve: Curve? = null, val canSkipSharpening: Boolean = false, val canKeepGrain: Boolean = false,
) {
    enum class Curve { PRESET, POINTS }
}

internal fun plainProcessing(info: CameraInfo): PlainProcessing {
    val camera = info.cameraCharacteristics
    val curves = camera.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)?.toSet().orEmpty()
    val edges = camera.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.toSet().orEmpty()
    return PlainProcessing(
        curve = when {
            // Only a curve of our own can also brighten the picture.
            CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE in curves -> PlainProcessing.Curve.POINTS
            CameraMetadata.TONEMAP_MODE_PRESET_CURVE in curves -> PlainProcessing.Curve.PRESET
            else -> null
        },
        canSkipSharpening = CameraMetadata.EDGE_MODE_OFF in edges,
        canKeepGrain = camera.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
            ?.contains(CameraMetadata.NOISE_REDUCTION_MODE_OFF) == true,
    )
}

/**
 * The sRGB curve as in and out pairs, after making the light [brightening] stops stronger. Dark tones bend most, so
 * the points sit closer together there.
 */
internal fun standardCurve(brightening: Float = 0f): FloatArray {
    val points = 32 // Every phone that takes a curve takes at least 64.
    val gain = 2f.pow(brightening)
    // A brightened curve reaches white early and needs one more point to stay there.
    val last = if (gain > 1f) points - 2 else points - 1
    return FloatArray(points * 2) { i ->
        val position = (i / 2) / last.toFloat()
        val linear = position * position
        when {
            i / 2 > last -> 1f
            i % 2 == 0 -> linear / gain
            linear == 1f -> 1f // Rounding would leave white just below 1.
            else -> LookMath.toEncoded(linear)
        }
    }
}

/**
 * Replaces everything set before, so an empty [ManualSettings] is fully automatic. [plain] is null
 * when the phone may process the picture its own way, and then [brightening] does nothing.
 * With [findFaces] the camera itself reports where faces are, which [faceShare] reads. It does not know whose they are.
 * For a [burst], which alone uses [boost], colour stays as it was and the pictures keep their grain, which merging removes better.
 */
internal fun CameraControl.applySettings(
    manual: ManualSettings, plain: PlainProcessing?, brightening: Float, watcher: FrameWatcher, findFaces: Boolean = false,
    burst: BurstStart? = null, boost: Int? = null,
) {
    applyCamera2InteropAsync {
        // Without this, CameraX adds to the earlier options and nothing could return to automatic.
        clearAllCaptureRequestOptions()
        repeatingCaptureCallback = watcher
        when (plain?.curve) {
            PlainProcessing.Curve.PRESET -> {
                setCaptureRequestOption(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_PRESET_CURVE)
                setCaptureRequestOption(CaptureRequest.TONEMAP_PRESET_CURVE, CameraMetadata.TONEMAP_PRESET_CURVE_SRGB)
            }
            PlainProcessing.Curve.POINTS -> {
                val curve = standardCurve(brightening)
                setCaptureRequestOption(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
                setCaptureRequestOption(CaptureRequest.TONEMAP_CURVE, TonemapCurve(curve, curve, curve))
            }
            null -> {}
        }
        if (plain?.canSkipSharpening == true) {
            setCaptureRequestOption(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        }
        if (findFaces) {
            setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE)
        }
        manual.exposure?.let {
            setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, it.iso)
            setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, it.shutterNs)
        }
        manual.focus?.let {
            setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        manual.whiteBalance?.let { setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, it) }
        if (burst != null) {
            setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_GAINS, burst.gains)
            setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_TRANSFORM, burst.transform)
            if (boost != null) setCaptureRequestOption(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, boost)
            if (plain?.canKeepGrain == true) {
                setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
            }
        }
    }
}

internal fun canFindFaces(info: CameraInfo) = info.cameraCharacteristics
    .get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
    ?.contains(CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE) == true

/** How much of the picture's short side the largest face takes up. 0 without faces. */
internal fun faceShare(result: CaptureResult, info: CameraInfo): Float {
    val picture = info.cameraCharacteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return 0f
    val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return 0f
    return (faces.maxOfOrNull { minOf(it.bounds.width(), it.bounds.height()) } ?: 0) /
        minOf(picture.width(), picture.height()).coerceAtLeast(1).toFloat()
}

/**
 * Every lens behind this camera. Android combines them into one camera and picks the lens itself, by
 * zoom, light and distance. A phone that keeps a lens as a separate camera does not list it here.
 */
internal fun readLenses(context: Context, info: CameraInfo): List<Lens> {
    val manager = context.getSystemService(CameraManager::class.java)
    val camera = info.cameraCharacteristics
    val standard = sensor("", camera) ?: return emptyList()
    val sensors = camera.physicalCameraIds.mapNotNull { id ->
        try {
            sensor(id, manager.getCameraCharacteristics(id))
        } catch (_: CameraAccessException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
    return lensesOf(sensors.ifEmpty { listOf(standard) }, standard)
}

private fun sensor(id: String, camera: CameraCharacteristics): Sensor? {
    val size = camera.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
    val pixels = camera.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)
        ?: camera.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: return null
    val steadying = camera.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
    return Sensor(
        id = id,
        focalMm = camera.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null,
        aperture = camera.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: return null,
        widthMm = size.width,
        heightMm = size.height,
        pixels = pixels.width.toLong() * pixels.height,
        closestFocus = camera.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
        isSteadied = steadying?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true,
        measuresFocus = camera.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION) !=
            CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED,
    )
}

/** What one lens did. Without [lensId], or if the phone leaves it out, what the whole camera did. */
internal fun TotalCaptureResult.of(lensId: String?): TotalCaptureResult = physicalCameraTotalResults[lensId] ?: this

/** What the camera did for one picture. */
internal data class FrameReport(
    val timestampNs: Long,
    /** The camera that took it, or null on a phone that does not say. */
    val cameraId: String?,
    val exposure: ManualSettings.Exposure?,
    val zoom: Float?,
    /** In dioptres (1 / metres). */
    val focus: Float?,
    val result: TotalCaptureResult,
)

/** Hears about every picture, on a camera thread. [lensId] is set when one lens was opened by itself. */
internal class FrameWatcher(
    private val lensId: String? = null,
    /** Gets the camera that took each picture, and when. Tells it once or twice for each, as early as it can. */
    private val onLens: (String, Long) -> Unit = { _, _ -> },
    private val onFrame: (FrameReport) -> Unit,
) : CameraCaptureSession.CaptureCallback() {
    /** The exposure the camera last used, so manual exposure can start from what is on screen. */
    @Volatile
    var latest: ManualSettings.Exposure? = null
        private set

    /** Some of the answers come early, which is in time to hide a change of lens before its picture is shown. */
    override fun onCaptureProgressed(session: CameraCaptureSession, request: CaptureRequest, partialResult: CaptureResult) {
        val id = partialResult.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: return
        val timestamp = partialResult.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        onLens(lensId ?: id, timestamp)
    }

    override fun onCaptureCompleted(
        session: CameraCaptureSession,
        request: CaptureRequest,
        result: TotalCaptureResult,
    ) {
        val own = result.of(lensId)
        val iso = own.get(CaptureResult.SENSOR_SENSITIVITY)
        val shutter = own.get(CaptureResult.SENSOR_EXPOSURE_TIME)
        val exposure = if (iso != null && shutter != null) ManualSettings.Exposure(iso, shutter) else null
        if (exposure != null) latest = exposure
        val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0
        val id = lensId ?: result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        if (id != null) onLens(id, timestamp)
        onFrame(
            FrameReport(
                timestampNs = timestamp,
                cameraId = id,
                exposure = exposure,
                zoom = result.get(CaptureResult.CONTROL_ZOOM_RATIO),
                focus = own.get(CaptureResult.LENS_FOCUS_DISTANCE),
                result = result,
            ),
        )
    }
}
