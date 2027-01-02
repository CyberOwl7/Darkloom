package app.darkloom.camera

import android.Manifest
import android.content.Intent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Takes photos as if it were dark, with the phone's night mode if it has one. */
@RunWith(AndroidJUnit4::class)
class NightPhotoTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    private fun openCamera() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain {
            model = CameraModel(context)
            model.pretendDark = true
            activity.setContent { CameraScreen(model, onOpenGallery = {}) }
        }
        waitFor("The camera did not open") { model.zoom != null }
        // The camera asks about night mode only after it has opened.
        SystemClock.sleep(3_000)
    }

    @After fun closeCamera() {
        if (::activity.isInitialized) onMain { activity.finish() }
    }

    @Test fun everyPhotoInTheDarkIsSaved() {
        openCamera()
        for (style in PhotoStyle.entries) {
            onMain { model.pickStyle(style) }
            SystemClock.sleep(3_000)
            takeOne("$style")
            // The camera has to work again afterwards.
            takeOne("$style, second")
        }
        onMain { model.pickStyle(PhotoStyle.NATURAL) }
    }

    @Test fun nightModeKeepsTheZoomAndOpensTheCameraAgain() {
        openCamera()
        assumeTrue("This phone has no night mode", SceneMode.NIGHT in model.sceneModes)
        assertEquals(SceneMode.NIGHT, model.sceneMode)
        onMain { model.zoomTo(2f) }
        SystemClock.sleep(1_500)
        val zoom = checkNotNull(model.zoom).zoomRatio
        onMain { model.takePhoto() }
        assertTrue("Night mode was not used", model.holdStill)
        assertNotNull("The ring does not fill", model.wait)
        waitFor("The photo did not end") { !model.takingPhoto }
        assertNull(model.wait)
        waitFor("The camera did not open again") { model.zoom != null && SceneMode.NIGHT in model.sceneModes }
        SystemClock.sleep(1_000)
        assertEquals(zoom, checkNotNull(model.zoom).zoomRatio, 0.05f)
        model.lastSaved?.let { context.contentResolver.delete(it, null, null) }
    }

    @Test fun nightModeCanBeTurnedOff() {
        openCamera()
        onMain { model.setAutomatic(SceneMode.NIGHT, false) }
        try {
            onMain { model.takePhoto() }
            assertFalse(model.holdStill)
            waitFor("No photo was saved") { model.lastSaved != null }
            context.contentResolver.delete(checkNotNull(model.lastSaved), null, null)
        } finally {
            onMain { model.setAutomatic(SceneMode.NIGHT, true) }
        }
    }

    private fun takeOne(name: String) {
        val before = model.lastSaved
        onMain { model.takePhoto() }
        waitFor("$name: no photo was saved") { model.lastSaved != before && !model.takingPhoto }
        context.contentResolver.delete(checkNotNull(model.lastSaved), null, null)
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("$failure. ${model.message} ${model.problem}")
            SystemClock.sleep(100)
        }
    }
}
