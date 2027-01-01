package app.darkloom.camera

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.compose.CameraXViewfinder
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Presses the shutter before the camera has opened. */
@RunWith(AndroidJUnit4::class)
class EarlyShutterTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    @Before fun openScreen() {
        assumeTrue("No camera", context.packageManager.hasSystemFeature("android.hardware.camera.any"))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain {
            model = CameraModel(context)
            activity.setContent { model.surface?.let { CameraXViewfinder(it, Modifier.fillMaxSize()) } }
        }
    }

    @After fun closeScreen() {
        onMain { scope.cancel() }
        if (::activity.isInitialized) onMain { activity.finish() }
    }

    @Test fun anEarlyPressTakesAPhotoOnceTheCameraIsOpen() {
        onMain {
            scope.launch { model.run(activity) }
            // The camera cannot open before this block ends.
            model.takePhoto()
            assertTrue("The press was lost", model.shutterWaiting)
        }
        waitFor("No photo was saved") { model.lastSaved != null }
        val uri = checkNotNull(model.lastSaved)
        try {
            val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { it, _, _ ->
                it.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                it.setTargetSampleSize(16)
            }
            val brightest = (0 until photo.width).maxOf { x ->
                (0 until photo.height).maxOf { y -> Color.green(photo.getPixel(x, y)) }
            }
            assertTrue("The photo is black: $brightest", brightest > 60)
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    @Test fun aForgottenPressTakesNoPhoto() {
        onMain {
            scope.launch { model.run(activity) }
            model.takePhoto()
            model.forgetPress()
        }
        waitFor("The camera did not open") { model.surface != null }
        onMain {
            assertFalse(model.takingPhoto)
            assertNull(model.lastSaved)
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(problem: String, isDone: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (true) {
            var done = false
            onMain { done = isDone() }
            if (done) return
            assertTrue("$problem: ${model.message ?: model.problem}", SystemClock.uptimeMillis() < end)
            SystemClock.sleep(50)
        }
    }
}
