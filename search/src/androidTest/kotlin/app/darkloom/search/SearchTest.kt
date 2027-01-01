package app.darkloom.search

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.MediaStore
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun findsWordsWithoutCaseOrAccentsAndReplacesOldOnes() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder<WordDatabase>(context).setDriver(AndroidSQLiteDriver()).build()
        val words = database.words()
        suspend fun find(word: String) = words.find(checkNotNull(matchQuery(word))).toSet()
        words.save(PhotoRow(1, 1, 1, true), "Beach Sky\nCAFÉ 24.50")
        words.save(PhotoRow(2, 1, 1, true), "Cat")
        assertEquals(setOf(1L), find("cafe"))
        assertEquals(setOf(1L), find("beaches"))
        assertEquals(setOf(1L), find("24"))
        assertEquals(setOf(2L), find("ca") - find("cafe"))
        words.save(PhotoRow(1, 2, 1, true), "Dog")
        assertEquals(emptySet<Long>(), find("beach"))
        words.forget(listOf(1L))
        assertEquals(emptySet<Long>(), find("dog"))
        assertEquals(listOf(2L), words.photos().map { it.id })
        database.close()
    }

    /** The whole path, with the real models. Needs no permission: an app may read what it saved itself. */
    @Test fun findsWritingInAPhotoAndForgetsADeletedOne() = runBlocking {
        val index = PhotoIndex.get(context)
        val resolver = context.contentResolver
        val uri = checkNotNull(
            resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "search_test_${System.nanoTime()}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/DarkloomTest")
                },
            ),
        )
        var deleted = false
        try {
            val picture = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
            Canvas(picture).apply {
                drawColor(Color.WHITE)
                drawText("Invoice Lighthouse", 80f, 420f, Paint().apply { textSize = 110f })
            }
            checkNotNull(resolver.openOutputStream(uri)).use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            val id = checkNotNull(uri.lastPathSegment).toLong()
            val folder = checkNotNull(
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.BUCKET_ID), null, null)?.use {
                    it.moveToFirst()
                    it.getLong(0)
                },
            )
            index.turnOn()
            index.limitTo(setOf(folder + 1))
            index.update()
            assertTrue("Read a photo in a folder that was not allowed", id !in index.find("lighthouse"))
            index.limitTo(setOf(folder))
            index.update()
            assertTrue(id in index.find("lighthouse"))
            // Turning it on also starts the background job, which may be reading the photo again just now.
            withTimeout(30_000) { index.state.first { it.total > 0 && it.read == it.total } }
            index.limitTo(emptySet())
            assertTrue("Kept words from a folder that is no longer allowed", id !in index.find("lighthouse"))
            index.limitTo(setOf(folder))
            index.update()
            assertTrue(id in index.find("lighthouse"))
            resolver.delete(uri, null, null)
            deleted = true
            index.update()
            assertTrue(id !in index.find("lighthouse"))
        } finally {
            // Android refuses to delete it twice, which would hide what really failed.
            if (!deleted) resolver.delete(uri, null, null)
            index.turnOff()
        }
    }
}
