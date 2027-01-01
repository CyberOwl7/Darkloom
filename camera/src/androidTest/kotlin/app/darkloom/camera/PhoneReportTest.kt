package app.darkloom.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Writes to the log what a phone lets Darkloom use, and the code name that `CameraTuning` needs. Run it first on a
 * new phone. It opens no camera, so the phone may be locked. `NightSizesTest` tells more about the night mode.
 */
@RunWith(AndroidJUnit4::class)
class PhoneReportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun listWhatThePhoneOffers() = runBlocking {
        val tuning = tuningOfThisPhone()
        log("${Build.MANUFACTURER}/${Build.DEVICE}, model ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, settings: ${tuning.phone ?: "general"}")
        val provider = ProcessCameraProvider.awaitInstance(context)
        val extensions = ExtensionsManager.getInstance(context, provider)
        val combined = mutableSetOf<String>()
        for ((name, facing) in listOf("Back" to CameraSelector.LENS_FACING_BACK, "Front" to CameraSelector.LENS_FACING_FRONT)) {
            val selector = CameraSelector.Builder().requireLensFacing(facing).build()
            if (!provider.hasCamera(selector)) continue
            val info = provider.getCameraInfo(selector)
            val lenses = readLenses(context, info)
            assertTrue("No lens could be read", lenses.isNotEmpty())
            combined += lenses.flatMap { it.ids }
            lenses.forEach { log("$name: $it") }
            log("$name: close-ups ${CloseUp.of(lenses, tuning) != null}")
            log("$name: ${manualLimits(info)}, ${plainProcessing(info)}")
            val formats = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats
            log("$name: RAW ${ImageCapture.OUTPUT_FORMAT_RAW_JPEG in formats}, Ultra HDR ${ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in formats}")
            log(
                "$name: night mode ${extensions.isExtensionAvailable(selector, ExtensionMode.NIGHT)}, " +
                    "says when it is dark ${info.isNightModeIndicatorSupported}, brighter dark videos ${info.isLowLightBoostSupported}",
            )
            val sizes = info.cameraCharacteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            log("$name: largest plain picture ${sizes?.getOutputSizes(ImageFormat.YUV_420_888)?.maxByOrNull { it.width.toLong() * it.height }}")
        }
        // Android combines lenses into one camera. Darkloom cannot reach a lens that the maker left out of it.
        val manager = context.getSystemService(CameraManager::class.java)
        for (id in manager.cameraIdList) {
            val camera = manager.getCameraCharacteristics(id)
            log(
                "Camera $id: facing ${camera.get(CameraCharacteristics.LENS_FACING)}, " +
                    "focal lengths ${camera.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList()}, " +
                    "lenses ${camera.physicalCameraIds}, listed above ${id in combined || camera.physicalCameraIds.any { it in combined }}",
            )
        }
    }

    private fun log(line: String) {
        Log.i("PhoneReport", line)
    }
}
