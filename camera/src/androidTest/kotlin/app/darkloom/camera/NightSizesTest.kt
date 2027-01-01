package app.darkloom.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Writes what the phone's night mode offers to the log. It opens no camera, so the phone may be locked. */
@RunWith(AndroidJUnit4::class)
class NightSizesTest {
    @Test fun listWhatNightModeOffers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(CameraManager::class.java)
        var found = false
        for (id in manager.cameraIdList) {
            val camera = manager.getCameraExtensionCharacteristics(id)
            if (NIGHT !in camera.supportedExtensions) continue
            found = true
            for ((name, format) in FORMATS) {
                val sizes = try {
                    camera.getExtensionSupportedSizes(NIGHT, format)
                } catch (e: IllegalArgumentException) {
                    Log.i(TAG, "Camera $id, $name: not offered (${e.message})")
                    continue
                }
                Log.i(TAG, "Camera $id, $name: $sizes")
                val largest = sizes.maxByOrNull { it.width.toLong() * it.height } ?: continue
                Log.i(TAG, "Camera $id, $name: $largest takes ${camera.getEstimatedCaptureLatencyRangeMillis(NIGHT, largest, format)} ms")
            }
            Log.i(TAG, "Camera $id, requests: ${camera.getAvailableCaptureRequestKeys(NIGHT).map { it.name }}")
            Log.i(TAG, "Camera $id, results: ${camera.getAvailableCaptureResultKeys(NIGHT).map { it.name }}")
            Log.i(TAG, "Camera $id, postview: ${camera.isPostviewAvailable(NIGHT)}, progress: ${camera.isCaptureProcessProgressAvailable(NIGHT)}")
        }
        assumeTrue("This phone has no night mode", found)
    }

    private companion object {
        const val TAG = "NightSizesTest"
        const val NIGHT = CameraExtensionCharacteristics.EXTENSION_NIGHT
        val FORMATS = listOf(
            "JPEG" to ImageFormat.JPEG, "JPEG_R" to ImageFormat.JPEG_R, "YUV" to ImageFormat.YUV_420_888,
            "YCBCR_P010" to ImageFormat.YCBCR_P010,
        )
    }
}
