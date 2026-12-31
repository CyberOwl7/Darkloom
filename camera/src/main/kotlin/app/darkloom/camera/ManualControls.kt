package app.darkloom.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.camera.camera2.interop.applyCamera2InteropAsync
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo

/** The only file that reaches past CameraX to Camera2, for controls CameraX does not have. */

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

/** Replaces everything set by hand before, so an empty [ManualSettings] is fully automatic. */
internal fun CameraControl.applyManual(manual: ManualSettings, watcher: ExposureWatcher) {
    applyCamera2InteropAsync {
        // Without this, CameraX adds to the earlier options and nothing could return to automatic.
        clearAllCaptureRequestOptions()
        repeatingCaptureCallback = watcher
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
    }
}

/** The exposure the camera last used, so manual exposure can start from what is on screen. */
internal class ExposureWatcher : CameraCaptureSession.CaptureCallback() {
    @Volatile
    var latest: ManualSettings.Exposure? = null
        private set

    override fun onCaptureCompleted(
        session: CameraCaptureSession,
        request: CaptureRequest,
        result: TotalCaptureResult,
    ) {
        val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
        val shutter = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
        latest = ManualSettings.Exposure(iso, shutter)
    }
}
