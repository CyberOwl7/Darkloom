package app.darkloom.camera

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Look
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Opens the real camera screen. A look two stops darker shows whether it is on the screen. */
@RunWith(AndroidJUnit4::class)
class LivePreviewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    @Before fun openCamera() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        val back = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        assumeTrue(
            "The back camera has no Ultra HDR",
            ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in ImageCapture.getImageCaptureCapabilities(back).supportedOutputFormats,
        )
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain {
            model = CameraModel(context) { _, _, _ -> Look(exposure = -2f) }
            model.pickStyle(PhotoStyle.NATURAL)
            activity.setContent { CameraScreen(model, onOpenGallery = {}) }
        }
    }

    @After fun closeCamera() {
        if (::activity.isInitialized) onMain { activity.finish() }
    }

    @Test fun theLookIsOnTheScreenWhilePhotosStayUltraHdr() {
        waitFor("Natural is not bright") { brightestOnScreen() > 240 }
        onMain { model.pickStyle(PhotoStyle.ENHANCED) }
        // Not black either, which would mean there is no picture at all.
        waitFor("The look is not on the screen") { brightestOnScreen() in 60..200 }

        onMain { model.takePhoto() }
        waitFor("No photo was saved") { model.lastSaved != null }
        val uri = checkNotNull(model.lastSaved)
        try {
            val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri))
            assertNotNull("The photo is not Ultra HDR", photo.gainmap)
        } finally {
            context.contentResolver.delete(uri, null, null)
        }

        onMain { model.pickStyle(PhotoStyle.NATURAL) }
        waitFor("The look did not go away") { brightestOnScreen() > 240 }
    }

    @Test fun aPinchZoomsInBothStyles() {
        for (style in PhotoStyle.entries) {
            onMain { model.pickStyle(style) }
            instrumentation.waitForIdleSync()
            // The last style's picture stays for a moment, so wait for the one that belongs to this style.
            waitFor("$style does not show") {
                (model.live != null) == (style == PhotoStyle.ENHANCED) && model.zoom != null && brightestOnScreen() > 60
            }
            assertTrue("$style starts zoomed", checkNotNull(model.zoom).zoomRatio < 1.05f)
            pinchOpen()
            waitFor("$style did not zoom") { (model.zoom?.zoomRatio ?: 0f) > 1.3f }
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 10_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError(failure)
            SystemClock.sleep(100)
        }
    }

    /** The brightest green in the middle of the picture, above the buttons. */
    private fun brightestOnScreen(): Int {
        val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        return (10..90 step 4).maxOf { x ->
            (30..60 step 2).maxOf { y -> Color.green(screen.getPixel(screen.width * x / 100, screen.height * y / 100)) }
        }
    }

    private fun pinchOpen() {
        val metrics = activity.resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val y = metrics.heightPixels * 0.42f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, fingers: Int, gap: Float) {
            val ids = Array(fingers) { PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val places = Array(fingers) {
                PointerCoords().apply { this.x = x; this.y = y + if (it == 0) -gap else gap; pressure = 1f; size = 1f }
            }
            val event = MotionEvent.obtain(
                down, SystemClock.uptimeMillis(), action, fingers, ids, places, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            instrumentation.uiAutomation.injectInputEvent(event, true)
            event.recycle()
        }
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        send(MotionEvent.ACTION_DOWN, 1, 100f)
        send(MotionEvent.ACTION_POINTER_DOWN or second, 2, 100f)
        for (gap in 110..300 step 10) {
            send(MotionEvent.ACTION_MOVE, 2, gap.toFloat())
            SystemClock.sleep(16)
        }
        send(MotionEvent.ACTION_POINTER_UP or second, 2, 300f)
        send(MotionEvent.ACTION_UP, 1, 300f)
    }
}
