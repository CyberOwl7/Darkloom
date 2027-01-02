package app.darkloom.camera

import android.Manifest
import android.content.Intent
import android.graphics.ImageDecoder
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.exifinterface.media.ExifInterface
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
import java.io.File

/** Takes photos as if it were dark, with the phone's night mode if it has one. */
@RunWith(AndroidJUnit4::class)
class NightPhotoTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity
    private lateinit var model: CameraModel

    private fun openCamera(prepare: (CameraModel) -> Unit = {}) {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        assumeTrue("No back camera", provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain {
            model = CameraModel(context)
            model.pretendDark = true
            prepare(model)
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

    /** Six or more pictures merged into one at full size. The photo is checked, not how good it looks. */
    @Test fun ourOwnBurstBecomesOnePhoto() {
        openCamera { it.mergesOwn = true }
        // An emulator's two cameras can differ in what they allow.
        if (SceneMode.NIGHT !in model.sceneModes && model.features.canSwitch) {
            onMain { model.switchLens() }
            SystemClock.sleep(4_000)
        }
        assumeTrue("No camera can be set by hand", SceneMode.NIGHT in model.sceneModes)
        for (style in PhotoStyle.entries) {
            onMain { model.pickStyle(style) }
            SystemClock.sleep(3_000)
            val before = model.lastSaved
            onMain { model.takePhoto() }
            assertTrue("$style: night mode was not used", model.holdStill)
            waitFor("$style: no photo was saved", seconds = 120) { model.lastSaved != before }
            val uri = checkNotNull(model.lastSaved)
            try {
                assertTrue("$style: another way was used", model.lastBurst == uri)
                val exif = checkNotNull(context.contentResolver.openInputStream(uri)).use(::ExifInterface)
                assertTrue(exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0) > 0)
                val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri))
                Log.i("NightBurst", "$style: saved ${photo.width}x${photo.height}, gain map ${photo.hasGainmap()}")
                assertTrue("The phone is upright, so the photo is too", photo.height > photo.width)
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
            waitFor("The camera did not open again") { model.zoom != null }
        }
        onMain { model.pickStyle(PhotoStyle.NATURAL) }
    }

    /**
     * Takes the same scene with our own burst and with the phone's night mode, for comparing them on a PC. Runs only
     * with `-e keepPhotos true`. The photos stay in this test app's own folder, until it is uninstalled.
     */
    @Test fun keepOurPhotoAndThePhones() {
        assumeTrue("Not asked to keep photos", InstrumentationRegistry.getArguments().getString("keepPhotos") == "true")
        openCamera()
        assumeTrue("This phone has no night mode", SceneMode.NIGHT in model.sceneModes)
        val folder = File(context.getExternalFilesDir(null), "photos").apply {
            deleteRecursively()
            mkdirs()
        }
        for (style in PhotoStyle.entries) {
            onMain { model.pickStyle(style) }
            for (isOwn in listOf(true, false)) {
                SystemClock.sleep(3_000)
                // The pictures behind one of them too. Writing them makes that photo take longer.
                val raw = if (isOwn && style == PhotoStyle.NATURAL) File(folder, "burst").apply { mkdirs() } else null
                onMain {
                    model.mergesOwn = isOwn
                    model.keepBurstIn = raw
                }
                val before = model.lastSaved
                val start = SystemClock.uptimeMillis()
                onMain { model.takePhoto() }
                waitFor("$style, own $isOwn: no photo was saved", seconds = 60) { model.lastSaved != before && !model.takingPhoto }
                val uri = checkNotNull(model.lastSaved)
                val name = "$style-${if (model.lastBurst == uri) "own" else "phone"}.jpg"
                Log.i("NightBurst", "$name saved ${SystemClock.uptimeMillis() - start} ms after the press")
                checkNotNull(context.contentResolver.openInputStream(uri)).use { photo ->
                    File(folder, name).outputStream().use { photo.copyTo(it) }
                }
                context.contentResolver.delete(uri, null, null)
                waitFor("The camera did not open again") { model.zoom != null }
            }
        }
        onMain { model.pickStyle(PhotoStyle.NATURAL) }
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

    private fun waitFor(failure: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("$failure. ${model.message} ${model.problem}")
            SystemClock.sleep(100)
        }
    }
}
