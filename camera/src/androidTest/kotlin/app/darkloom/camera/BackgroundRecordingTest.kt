package app.darkloom.camera

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Records with the real camera screen while it is hidden. */
@RunWith(AndroidJUnit4::class)
class BackgroundRecordingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    @Before fun openScreen() {
        for (permission in listOf("CAMERA", "RECORD_AUDIO", "POST_NOTIFICATIONS")) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, "android.permission.$permission")
        }
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        showScreen()
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
    }

    /** With [matching], the screen and the recording are drawn together, as on a phone with several lenses. */
    private fun openCamera(matching: Boolean) {
        onMain {
            model = CameraModel(context)
            model.matchLenses = matching
            model.switchMode(CameraMode.VIDEO)
            activity.setContent { CameraScreen(model, onOpenGallery = {}) }
        }
        waitFor("The camera did not open") { model.surface != null && model.zoom != null }
        SystemClock.sleep(2_000)
    }

    @After fun closeCamera() {
        showScreen()
        if (::activity.isInitialized) onMain { activity.finish() }
        if (::model.isInitialized) model.lastSaved?.let { context.contentResolver.delete(it, null, null) }
    }

    @Test fun recordsWhileMinimizedAndWhileTheScreenIsOff() = recordWhileHidden(matching = false)

    @Test fun recordsWhileHiddenWithMatchedLenses() = recordWhileHidden(matching = true)

    private fun recordWhileHidden(matching: Boolean) {
        openCamera(matching)
        onMain { model.startRecording() }
        recordMore("on the screen")
        val surface = model.surface

        shell("input keyevent HOME")
        waitFor("The app is still shown") { activity.lifecycle.currentState == Lifecycle.State.CREATED }
        val hiddenFrom = model.recordedNs / 1_000
        recordMore("minimized")
        shell("input keyevent SLEEP")
        waitFor("The screen is still on") { !power.isInteractive }
        recordMore("with the screen off")
        assertEquals("Recording video", notification()?.extras?.getString(Notification.EXTRA_TITLE))

        val hiddenTo = model.recordedNs / 1_000
        showScreen()
        val back = Intent(context, ComponentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        context.startActivity(back)
        waitFor("The app did not come back") { activity.lifecycle.currentState == Lifecycle.State.RESUMED }
        recordMore("back on the screen")
        // CameraX asks for a new surface whenever it sets the camera up again.
        assertSame("The camera was set up again during the recording", surface, model.surface)
        val recorded = model.recordedNs / 1_000
        onMain { model.stopRecording() }

        val saved = waitForVideo()
        // An emulator's camera alone can pause for half a second. Short gaps in the picture need a check on a phone.
        for ((kind, limit) in listOf("video/" to 1_000_000, "audio/" to 500_000)) {
            val times = sampleTimes(saved, kind)
            val gaps = times.zipWithNext { a, b -> a - times[0] to b - a }
            val longestGap = gaps.maxOf { it.second }
            val (hidden, shown) = gaps.partition { it.first in hiddenFrom..hiddenTo }
            fun rate(gaps: List<Pair<Long, Long>>) = gaps.size * 1e6 / gaps.sumOf { it.second }
            Log.i("BackgroundRecordingTest", "$kind ${times.size} samples, longest gap $longestGap us, matching $matching, " +
                "a second: %.1f hidden, %.1f shown, longest gap hidden ${hidden.maxOf { it.second }} us, at ${gaps.maxBy { it.second }.first} us, hidden from $hiddenFrom to $hiddenTo us"
                    .format(rate(hidden), rate(shown)))
            assertTrue("$kind ends at ${times.last()} of $recorded us", times.last() > recorded - 1_000_000)
            if (matching && kind == "video/") {
                // An emulator without a graphics chip draws matched pictures slowly. Being hidden must not add to that.
                assertTrue("Hidden, it records too few pictures", rate(hidden) > rate(shown) / 2)
                assertTrue("It stops while hidden", hidden.maxOf { it.second } < maxOf(1_000_000, 2 * shown.maxOf { it.second }))
            } else {
                assertTrue("$kind stops for $longestGap us", longestGap < limit)
            }
        }
    }

    @Test fun theNotificationPausesAndStops() {
        openCamera(matching = false)
        onMain { model.startRecording() }
        recordMore("on the screen")
        shell("input keyevent HOME")
        recordMore("minimized")

        press("Pause")
        waitFor("It did not pause") { model.recordingState == RecordingState.PAUSED }
        press("Resume")
        waitFor("It did not resume") { model.recordingState == RecordingState.RECORDING }
        recordMore("after a pause")
        press("Stop")
        waitForVideo()
        waitFor("The notification stayed") { notification() == null }
    }

    private fun recordMore(where: String) {
        val start = model.recordedNs
        waitFor("It does not record $where") { model.recordedNs > start + 3_000_000_000 }
    }

    private fun waitForVideo(): Uri {
        waitFor("No video was saved: ${model.message}") { model.lastSaved != null }
        return checkNotNull(model.lastSaved)
    }

    private fun notification() = notifications.activeNotifications.firstOrNull()?.notification

    private fun press(label: String) {
        waitFor("The notification has no $label") { notification()?.actions?.any { it.title == label } == true }
        notification()!!.actions.first { it.title == label }.actionIntent.send()
    }

    private fun sampleTimes(video: Uri, kind: String): List<Long> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, video, null)
            val track = (0 until extractor.trackCount).first {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith(kind)
            }
            extractor.selectTrack(track)
            return buildList {
                while (extractor.sampleTime >= 0) {
                    add(extractor.sampleTime)
                    extractor.advance()
                }
            }.sorted()
        } finally {
            extractor.release()
        }
    }

    private fun showScreen() {
        shell("input keyevent WAKEUP")
        shell("wm dismiss-keyguard")
    }

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        // The command has ended once there is nothing left to read.
        ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.forEachLine { } }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError(failure)
            SystemClock.sleep(100)
        }
    }
}
