package app.darkloom.camera

import android.Manifest
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.MotionEvent.PointerCoords
import android.view.MotionEvent.PointerProperties
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Look
import app.darkloom.engine.LivePicture
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.pow
import kotlin.math.sqrt

/** Opens the real camera screen. A look two stops darker shows whether it is on the screen. */
@RunWith(AndroidJUnit4::class)
class LivePreviewTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel
    private var hasUltraHdr = false
    @Volatile private var look = Look(exposure = -2f)

    private fun openCamera(reader: FrameReader? = null, content: @Composable () -> Unit = { CameraScreen(model, onOpenGallery = {}) }) {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        val back = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        hasUltraHdr = ImageCapture.OUTPUT_FORMAT_JPEG_ULTRA_HDR in
            ImageCapture.getImageCaptureCapabilities(back).supportedOutputFormats
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain {
            model = CameraModel(context) { _, _, _, _ -> look }
            model.reader = reader
            model.pickStyle(PhotoStyle.NATURAL)
            activity.setContent { content() }
        }
    }

    @After fun closeCamera() {
        if (::activity.isInitialized) onMain { activity.finish() }
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    @Test fun theLookIsOnTheScreenWhilePhotosStayUltraHdr() {
        openCamera()
        assumeTrue("The back camera has no Ultra HDR", hasUltraHdr)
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
        openCamera()
        waitFor("The camera did not open") { model.zoom != null }
        // Some emulators' back camera cannot zoom while the front one can.
        if (!canZoom() && model.features.canSwitch) {
            onMain { model.switchLens() }
            waitFor("The front camera did not open") { model.zoom != null && model.facing == CameraSelector.LENS_FACING_FRONT }
            SystemClock.sleep(1_500)
        }
        assumeTrue("No camera here can zoom: ${model.zoom}", canZoom())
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

    @Test fun bothStylesCanBeSearchedForCodes() {
        val pictures = AtomicReference<LivePicture?>()
        openCamera(object : FrameReader {
            override val isOn = true
            override fun read(picture: LivePicture) = pictures.set(picture)
        })
        for (style in PhotoStyle.entries) {
            onMain { model.pickStyle(style) }
            waitFor("$style does not show") { (model.live != null) == (style == PhotoStyle.ENHANCED) && model.zoom != null }
            pictures.set(null)
            waitFor("$style delivers no pictures") {
                // A picture of one shade would mean that nothing was copied.
                pictures.get()?.greys?.let { it.toSet().size > 20 } == true
            }
            val picture = checkNotNull(pictures.get())
            assertTrue("$style: ${picture.width} x ${picture.height}", maxOf(picture.width, picture.height) >= 640)
            assertEquals(picture.width * picture.height, picture.greys.size)
            Log.i("LivePreviewTest", "$style is read at ${picture.width} x ${picture.height}")
        }
    }

    /** CameraX draws Natural itself, so it shows which way up each camera's picture belongs. */
    @Test fun bothStylesShowThePictureTheSameWayUp() {
        look = Look.NEUTRAL
        // Only the picture. Buttons would be compared too, and the whole screen keeps a phone upright but not a tablet.
        openCamera {
            val owner = LocalLifecycleOwner.current
            LaunchedEffect(model.style, model.facing) { model.run(owner) }
            FollowRotation(model)
            Viewfinder(model, showGrid = false)
        }
        waitFor("The camera did not open") { model.zoom != null }
        val results = mutableListOf<String>()
        var wrong = false
        for (lens in 1..if (model.features.canSwitch) 2 else 1) {
            if (lens == 2) onMain { model.switchLens() }
            for (turn in listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_270)) {
                instrumentation.uiAutomation.setRotation(turn)
                waitFor("The screen did not turn") { activity.display?.rotation == turn }
                var natural = pictures(PhotoStyle.NATURAL)
                var enhanced = pictures(PhotoStyle.ENHANCED)
                // The emulator's scene moves, and a slow one may not show the same moment in both styles at first.
                for (again in 1..2) {
                    if (likeness(natural, enhanced) >= 0.85) break
                    natural = pictures(PhotoStyle.NATURAL)
                    enhanced = pictures(PhotoStyle.ENHANCED)
                }
                val upright = likeness(natural, enhanced)
                val others = listOf<Pair<String, (List<Int>) -> List<Int>>>(
                    "upside down" to { it.reversed() },
                    "mirrored" to { it.chunked(GRID).flatMap { row -> row.reversed() } },
                    "flipped" to { it.chunked(GRID).reversed().flatten() },
                ).map { (name, turned) -> name to likeness(natural.map(turned), enhanced) }
                results += "lens ${model.facing}, ${turn * 90} degrees: same $upright, $others"
                Log.i("LivePreviewTest", results.last())
                if (upright < 0.85 || others.any { it.second >= upright }) wrong = true
            }
        }
        assertFalse(results.joinToString("\n"), wrong)
    }

    /** A few pictures of one style, each as the brightness of a square grid of places around the middle. */
    private fun pictures(style: PhotoStyle): List<List<Int>> {
        onMain { model.pickStyle(style) }
        waitFor("$style does not show") {
            (model.live != null) == (style == PhotoStyle.ENHANCED) && model.zoom != null && brightestOnScreen() > 60
        }
        // The last style's picture stays for a moment.
        SystemClock.sleep(1_500)
        return List(4) {
            SystemClock.sleep(200)
            val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false)
            val reach = minOf(screen.width, screen.height) * 0.3f
            List(GRID * GRID) { i ->
                val x = screen.width / 2 + reach * (2f * (i % GRID) / (GRID - 1) - 1)
                val y = screen.height / 2 + reach * (2f * (i / GRID) / (GRID - 1) - 1)
                Color.green(screen.getPixel(x.toInt(), y.toInt()))
            }
        }
    }

    /** The best match, because the emulator's scene moves between pictures. */
    @JvmName("bestLikeness")
    private fun likeness(a: List<List<Int>>, b: List<List<Int>>): Double =
        a.maxOf { one -> b.maxOf { likeness(one, it) } }

    /** 1 when two pictures rise and fall in the same places, 0 when they have nothing in common. */
    private fun likeness(a: List<Int>, b: List<Int>): Double {
        val middleA = a.average()
        val middleB = b.average()
        val together = a.indices.sumOf { (a[it] - middleA) * (b[it] - middleB) }
        return together / sqrt(a.sumOf { (it - middleA).pow(2) } * b.sumOf { (it - middleB).pow(2) })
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

    private fun canZoom() = (model.zoom?.maxZoomRatio ?: 1f) > 1.5f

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

    private companion object {
        const val GRID = 24
    }
}
