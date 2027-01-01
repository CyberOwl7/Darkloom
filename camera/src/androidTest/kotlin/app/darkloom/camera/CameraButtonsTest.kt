package app.darkloom.camera

import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the real camera screen with the phone's buttons, the back gesture and taps beside the controls. */
@RunWith(AndroidJUnit4::class)
class CameraButtonsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    @Before fun openCamera() {
        for (permission in listOf("CAMERA", "RECORD_AUDIO", "POST_NOTIFICATIONS")) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, "android.permission.$permission")
        }
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        shell("input keyevent WAKEUP")
        shell("wm dismiss-keyguard")
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain {
            model = CameraModel(context)
            model.pickVolumeKeys(VolumeKeys.SHUTTER)
            activity.setContent { CameraScreen(model, onOpenGallery = {}) }
        }
        waitForCamera()
    }

    @After fun closeCamera() {
        if (::activity.isInitialized) onMain { activity.finish() }
        if (::model.isInitialized) {
            onMain { model.pickVolumeKeys(VolumeKeys.SHUTTER) }
            model.lastSaved?.let { context.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun aVolumeKeyTakesAPhoto() {
        press("VOLUME_DOWN")
        waitFor("No photo was saved") { model.lastSaved != null }
    }

    @Test fun volumeKeysZoomIfTheUserWantsThat() {
        onMain { model.pickVolumeKeys(VolumeKeys.ZOOM) }
        val start = model.shownZoom
        assumeTrue("The camera cannot zoom", model.zoom!!.maxZoomRatio > start * 1.2f)
        press("VOLUME_UP")
        waitFor("It did not zoom in") { model.shownZoom > start * 1.1f }
        press("VOLUME_DOWN")
        waitFor("It did not zoom out") { model.shownZoom < start * 1.05f }
        assertEquals("It took a photo", null, model.lastSaved)
    }

    @Test fun aTapBesideTheControlsOrGoingBackHidesThem() {
        openControls()
        val screen = context.resources.displayMetrics
        shell("input tap ${screen.widthPixels / 2} ${screen.heightPixels * 3 / 10}")
        waitFor("A tap beside the controls left them open") { find(IN_CONTROLS) == null }

        openControls()
        press("BACK")
        waitFor("Going back left the controls open") { find(IN_CONTROLS) == null }
        assertTrue("Going back also left the camera", isShown())
        assertEquals("Going back also asked about leaving", null, find(LEAVE))
    }

    @Test fun leavingTakesGoingBackTwice() {
        press("BACK")
        waitFor("It did not ask") { find(LEAVE) != null }
        assertTrue("It left at once", isShown())
        waitFor("The question stayed") { find(LEAVE) == null }

        press("BACK")
        waitFor("It did not ask again") { find(LEAVE) != null }
        press("BACK")
        waitFor("It did not leave") { !isShown() }
    }

    @Test fun aRecordingStartsAndStopsWithAVolumeKeyAndGoesOnAfterLeaving() {
        onMain { model.switchMode(CameraMode.VIDEO) }
        SystemClock.sleep(1_000)
        waitForCamera()
        press("VOLUME_UP")
        waitFor("It did not start") { model.recordedNs > 1_000_000_000 }

        press("BACK")
        waitFor("It did not ask") { find(LEAVE) != null }
        press("BACK")
        waitFor("It did not leave") { activity.lifecycle.currentState == Lifecycle.State.CREATED }
        val left = model.recordedNs
        waitFor("The recording ended") { model.recordedNs > left + 2_000_000_000 }

        val back = Intent(context, ComponentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        context.startActivity(back)
        waitFor("The app did not come back") { isShown() }
        SystemClock.sleep(1_000)
        press("VOLUME_UP")
        waitFor("It did not stop") { model.lastSaved != null }
    }

    /** As when the phone is locked and its camera shortcut opens a second screen. */
    @Test fun aSecondScreenTakesTheCameraAndGivesItBack() {
        val second = openSecondScreen()
        waitFor("The second screen got no camera") { model.screen === second && model.surface != null && model.zoom != null }
        onMain { second.finish() }
        waitFor("The first screen did not get it back") { model.screen === activity && model.surface != null && model.zoom != null }
    }

    @Test fun aSecondScreenDoesNotEndARecording() {
        onMain { model.switchMode(CameraMode.VIDEO) }
        SystemClock.sleep(1_000)
        waitForCamera()
        onMain { model.startRecording() }
        waitFor("It did not start") { model.recordedNs > 1_000_000_000 }
        val second = openSecondScreen()
        try {
            val before = model.recordedNs
            waitFor("The recording ended") { model.recordedNs > before + 2_000_000_000 }
            press("VOLUME_UP")
            waitFor("The second screen could not stop it") { model.lastSaved != null }
            waitFor("The second screen got no camera") { model.screen === second && model.surface != null }
        } finally {
            onMain { second.finish() }
        }
    }

    private fun openSecondScreen(): ComponentActivity {
        val intent = Intent(context, ComponentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val second = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain { second.setContent { CameraScreen(model, onOpenGallery = {}, overLockScreen = true) } }
        return second
    }

    private fun waitForCamera() {
        waitFor("The camera did not open") { model.surface != null && model.zoom != null }
        SystemClock.sleep(1_000)
    }

    private fun openControls() {
        waitFor("There is no button for the controls") { find("Camera controls") != null }
        val button = Rect().also { find("Camera controls")!!.getBoundsInScreen(it) }
        shell("input tap ${button.centerX()} ${button.centerY()}")
        waitFor("The controls did not open") { find(IN_CONTROLS) != null }
    }

    /** Looks for something on the screen whose text or description starts with [words]. */
    private fun find(words: String): AccessibilityNodeInfo? {
        instrumentation.uiAutomation.clearCache()
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.text?.startsWith(words) == true || node.contentDescription?.startsWith(words) == true) return node
            return (0 until node.childCount).firstNotNullOfOrNull { search(node.getChild(it)) }
        }
        return search(instrumentation.uiAutomation.rootInActiveWindow)
    }

    private fun isShown() = activity.lifecycle.currentState == Lifecycle.State.RESUMED

    private fun press(key: String) = shell("input keyevent $key")

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        // The command has ended once there is nothing left to read.
        ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.forEachLine { } }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("$failure: ${model.message ?: model.problem}")
            SystemClock.sleep(100)
        }
    }

    private companion object {
        /** A label that is only in the controls. */
        const val IN_CONTROLS = "Timer"
        const val LEAVE = "Go back again to leave"
    }
}
