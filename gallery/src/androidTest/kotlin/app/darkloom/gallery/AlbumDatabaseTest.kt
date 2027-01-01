package app.darkloom.gallery

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumDatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun deletingAnAlbumRemovesItsItemsOnly() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder<AlbumDatabase>(context)
            .setDriver(AndroidSQLiteDriver()).build()
        val albums = database.albums()
        val trip = albums.create(AlbumRow(name = "Trip"))
        val cats = albums.create(AlbumRow(name = "Cats"))
        albums.add(listOf(AlbumItemRow(trip, 1), AlbumItemRow(trip, 2), AlbumItemRow(cats, 1)))
        albums.add(listOf(AlbumItemRow(trip, 1)))
        assertEquals(3, albums.items().first().size)
        albums.delete(trip)
        assertEquals(listOf(AlbumItemRow(cats, 1)), albums.items().first())
        database.close()
    }

    /** Needs no permission: an app may always read what it saved itself. */
    @Test fun aSavedPhotoAppearsInTheLibrary() {
        val resolver = context.contentResolver
        val uri = checkNotNull(
            resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "gallery_test_${System.nanoTime()}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DarkloomTest")
                },
            ),
        )
        try {
            checkNotNull(resolver.openOutputStream(uri)).use {
                Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
            }
            val library = MediaLibrary(resolver)
            val folder = library.folders().single { it.path == "Pictures/DarkloomTest/" }
            assertTrue(folder.count > 0)
            val found = library.load(trashed = false, listOf(folder.id)).single { it.uri == uri }
            assertTrue(library.load(trashed = false, listOf(folder.id + 1)).none { it.uri == uri })
            assertEquals("DarkloomTest", found.folderName)
            assertTrue(found.takenMs > 0)
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
