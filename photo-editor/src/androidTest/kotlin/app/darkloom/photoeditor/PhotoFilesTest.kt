package app.darkloom.photoeditor

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Framing
import app.darkloom.core.Look
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Uses only photos it makes itself, in the phone's real photo library, and removes them again. */
@RunWith(AndroidJUnit4::class)
class PhotoFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val files = PhotoFiles(context)
    private val made = mutableListOf<Uri>()

    private val edit = Edit(
        Look(exposure = 0.3f, filter = Look(saturation = -1f)),
        Framing(turns = 1, left = 0f, top = 0f, right = 1f, bottom = 0.5f),
        listOf(Stroke(Color.RED, 0.1f, listOf(0.1f, 0.5f, 0.4f, 0.5f)), Label(Color.WHITE, 0.1f, "Hi", 0.2f, 0.2f)),
    )

    @After fun cleanUp() = made.forEach { resolver.delete(it, null, null) }

    /** A 400 by 300 Ultra HDR photo with a date, as a camera would save it. */
    private fun ultraHdrPhoto(gainmapConfig: Bitmap.Config = Bitmap.Config.ARGB_8888): Uri {
        val photo = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 120, 160)) }
        photo.gainmap = Gainmap(
            Bitmap.createBitmap(100, 75, gainmapConfig).apply { eraseColor(Color.argb(if (gainmapConfig == Bitmap.Config.ALPHA_8) 200 else 255, 200, 200, 200)) },
        ).apply {
            setRatioMax(4f, 4f, 4f)
            displayRatioForFullHdr = 4f
        }
        val file = File.createTempFile("original", ".jpg", context.cacheDir)
        file.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, DATE)
            saveAttributes()
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "editor_test_${System.nanoTime()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DarkloomTest")
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        made += uri
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(file.readBytes()) }
        file.delete()
        return uri
    }

    private fun save(source: Uri, edit: Edit, copy: Uri?) = files.save(source, edit, copy).also { if (it !in made) made += it }

    private fun bytes(uri: Uri) = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }

    @Test fun aSavedCopyStaysUltraHdrAndTheOriginalStaysUntouched() {
        val original = ultraHdrPhoto()
        val before = bytes(original)
        assertNotNull("The test photo must be Ultra HDR", files.decode(original).gainmap)

        val copy = save(original, edit, null)

        assertArrayEquals(before, bytes(original))
        val saved = files.decode(copy)
        assertEquals(300 to 200, saved.width to saved.height)
        assertEquals(DATE, resolver.openInputStream(copy)?.use(::ExifInterface)?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        val gainmap = checkNotNull(saved.gainmap) { "The copy lost its gain map" }
        assertEquals(4f, gainmap.ratioMax[0], 0.1f)

        // The red line runs down the middle after the turn. It must be drawn, and must not glow.
        assertTrue(Color.red(saved.getPixel(150, 100)) > 200 && Color.green(saved.getPixel(150, 100)) < 60)
        val marked = level(gainmap, 150, 100)
        val plain = level(gainmap, 20, 180)
        assertTrue("marked $marked, plain $plain", marked < 20 && plain > 180)
        // The filter leaves only greys.
        val grey = saved.getPixel(20, 180)
        assertTrue(maxOf(Color.red(grey), Color.green(grey), Color.blue(grey)) - minOf(Color.red(grey), Color.green(grey), Color.blue(grey)) <= 4)
    }

    /** The gain map's value under a pixel of the 300 by 200 photo. */
    private fun level(gainmap: Gainmap, x: Int, y: Int): Int {
        val contents = gainmap.gainmapContents
        val pixel = contents.getPixel(contents.width * x / 300, contents.height * y / 200)
        return if (contents.config == Bitmap.Config.ALPHA_8) Color.alpha(pixel) else Color.green(pixel)
    }

    @Test fun aSavedCopyReopensWithEveryStepAdjustable() {
        val original = ultraHdrPhoto()
        assertNull(files.open(original).copy)
        val copy = save(original, edit, null)

        val opened = files.open(copy)
        assertEquals(original, opened.source)
        assertEquals(copy, opened.copy)
        assertEquals(edit, opened.edit)

        val changed = edit.copy(framing = Framing())
        assertEquals(copy, save(opened.source, changed, opened.copy))
        assertEquals(changed, files.open(copy).edit)
        assertEquals(400, files.decode(copy).width)
        assertNotNull(files.decode(copy).gainmap)

        val second = save(opened.source, edit, null)
        assertNotEquals(copy, second)
        assertEquals(changed, files.open(copy).edit)
    }

    @Test fun aCopyOpensAsAnOrdinaryPhotoOnceItsOriginalIsGone() {
        val original = ultraHdrPhoto()
        val copy = save(original, edit, null)
        resolver.delete(original, null, null)
        made -= original
        val opened = files.open(copy)
        assertTrue(opened.sourceIsGone)
        assertEquals(copy, opened.source)
        assertEquals(Edit(), opened.edit)
        assertNull(opened.copy)
    }

    @Test fun aCopyChangedByAnotherAppOpensAsAnOrdinaryPhoto() {
        val copy = save(ultraHdrPhoto(), edit, null)
        checkNotNull(resolver.openOutputStream(copy, "wa")).use { it.write(0) }
        val opened = files.open(copy)
        assertEquals(copy, opened.source)
        assertNull(opened.copy)
    }

    @Test fun aDraftBelongsToOnePhoto() {
        val photo = Uri.parse("content://media/external/images/media/1")
        files.saveDraft(photo, edit)
        assertEquals(edit, files.loadDraft(photo))
        assertNull(files.loadDraft(Uri.parse("content://media/external/images/media/2")))
        files.deleteDraft()
        assertNull(files.loadDraft(photo))
    }

    private companion object {
        const val DATE = "2025:06:01 12:30:00"
    }

    @Test fun removalsAreFilledOnceAndStayInsideWhatWasCovered() {
        var runs = 0
        val red = Color.rgb(200, 0, 0)
        val remover = ObjectRemover { picture, hole ->
            runs++
            IntArray(picture.size) { if (hole[it]) red else picture[it] }
        }
        val photo = ultraHdrPhoto()
        val first = Removal(listOf(Stroke(0, 0.1f, listOf(0.2f, 0.5f, 0.3f, 0.5f))))
        val second = Removal(listOf(Stroke(0, 0.1f, listOf(0.8f, 0.5f))))
        val one = Edit(removals = listOf(first))
        val both = Edit(removals = listOf(first, second))
        val withRemover = PhotoFiles(context, remover)

        val result = withRemover.render(photo, both)
        assertEquals(red, result.getPixel(100, 150))
        assertEquals(red, result.getPixel(320, 150))
        assertEquals(files.decode(photo).getPixel(200, 150), result.getPixel(200, 150))
        assertNotNull(result.gainmap)
        assertNotNull("The editor shows the removal on a copy", files.decode(photo).drawableCopy().gainmap)
        withRemover.render(photo, both)
        assertEquals("Each removal needs the model once", 2, runs)

        assertEquals(files.decode(photo).getPixel(320, 150), withRemover.render(photo, one).getPixel(320, 150))
        assertEquals(red, withRemover.render(photo, both).getPixel(320, 150))
        assertEquals("Undoing and redoing need no work", 2, runs)
        withRemover.render(photo, Edit(removals = listOf(second, first)))
        assertEquals("What follows a change is made again", 4, runs)
    }

    /** Phones save a grey gain map, which Android keeps in another form than a coloured one. */
    @Test fun aGreyGainMapSurvivesARemoval() {
        fun glow(photo: Bitmap) = checkNotNull(photo.gainmap).gainmapContents.let {
            assertEquals(Bitmap.Config.ALPHA_8, it.config)
            Color.alpha(it.getPixel(it.width / 2, it.height / 10))
        }
        val photo = ultraHdrPhoto(Bitmap.Config.ALPHA_8)
        val opened = files.decode(photo)
        assertEquals(200f, glow(opened).toFloat(), 3f)
        assertEquals("The editor shows the removal on a copy", glow(opened), glow(opened.drawableCopy()))

        val removal = Removal(listOf(Stroke(0, 0.1f, listOf(0.2f, 0.5f, 0.3f, 0.5f))))
        val edit = Edit(marks = listOf(Stroke(Color.RED, 0.1f, listOf(0.8f, 0.8f))), removals = listOf(removal))
        val saved = PhotoFiles(context, ObjectRemover { picture, _ -> picture }).save(photo, edit, null).also { made += it }
        assertEquals(200f, glow(files.decode(saved)).toFloat(), 3f)
    }
}
