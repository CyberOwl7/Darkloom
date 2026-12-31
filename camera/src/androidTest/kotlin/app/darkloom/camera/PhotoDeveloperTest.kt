package app.darkloom.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Look
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Uses only photos it makes itself, in the phone's real photo library, and removes them again. */
@RunWith(AndroidJUnit4::class)
class PhotoDeveloperTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val developer = PhotoDeveloper(context, "DCIM/DarkloomTest")
    private val made = mutableListOf<Uri>()

    @After fun cleanUp() = made.forEach { resolver.delete(it, null, null) }

    /** A 400 by 300 Ultra HDR photo stored on its side, as phone cameras store upright ones. */
    private fun capture(from: PhotoDeveloper = developer): File {
        val photo = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 90, 90)) }
        photo.gainmap = Gainmap(
            Bitmap.createBitmap(100, 75, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 200, 200)) },
        ).apply {
            setRatioMax(4f, 4f, 4f)
            displayRatioForFullHdr = 4f
        }
        val file = from.newFile("developer_test_${System.nanoTime()}")
        file.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, DATE)
            setAttribute(ExifInterface.TAG_ORIENTATION, "${ExifInterface.ORIENTATION_ROTATE_90}")
            saveAttributes()
        }
        return file
    }

    private fun develop(file: File, look: Look) = runBlocking { developer.develop(file) { look } }?.also { made += it }

    private fun decode(uri: Uri) = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

    private fun bytes(uri: Uri) = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    @Test fun aDevelopedPhotoIsBrighterUprightAndStillUltraHdr() {
        val file = capture()
        val uri = checkNotNull(develop(file, Look(exposure = 1f)))
        val saved = decode(uri)
        assertEquals(300 to 400, saved.width to saved.height)
        // One stop up from 90 is 124.
        assertEquals(124f, Color.green(saved.getPixel(150, 200)).toFloat(), 3f)
        assertNotNull("The photo lost its gain map", saved.gainmap)
        val details = checkNotNull(resolver.openInputStream(uri)).use(::ExifInterface)
        assertEquals(DATE, details.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals(0, details.rotationDegrees)
        assertFalse(file.exists())
    }

    @Test fun aPhotoThatCannotBeDevelopedIsSavedAsItWasTaken() {
        val file = capture()
        val before = file.readBytes()
        val uri = checkNotNull(runBlocking { developer.develop(file) { error("No look") } }).also { made += it }
        assertArrayEquals(before, bytes(uri))
        assertFalse(file.exists())
    }

    @Test fun aPhotoLeftBehindIsSavedAtTheNextStart() {
        val file = capture()
        val before = file.readBytes()
        // This one took it, so it is still being worked on.
        assertNull(runBlocking { developer.saveLeftovers() })
        val afterRestart = PhotoDeveloper(context, "DCIM/DarkloomTest")
        val uri = checkNotNull(runBlocking { afterRestart.saveLeftovers() }).also { made += it }
        assertArrayEquals(before, bytes(uri))
        assertTrue(!file.exists())
        assertNull(runBlocking { afterRestart.saveLeftovers() })
    }

    private companion object {
        const val DATE = "2025:06:01 12:30:00"
    }
}
