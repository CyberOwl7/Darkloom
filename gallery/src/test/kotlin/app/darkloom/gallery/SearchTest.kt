package app.darkloom.gallery

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

class SearchTest {
    private fun item(id: Long, taken: String, folder: String = "Camera", video: Boolean = false, mime: String = "image/jpeg") =
        MediaItem(
            id = id, isVideo = video, takenMs = Instant.parse(taken).toEpochMilli(), modifiedS = 0, durationMs = 0,
            folderId = 1, folderName = folder, isFavourite = id == 1L, mimeType = mime,
        )

    private val items = listOf(
        item(4, "2026-12-24T12:00:00Z", folder = "Café trips"),
        item(3, "2026-05-03T12:00:00Z", video = true),
        item(2, "2026-05-02T12:00:00Z", mime = "image/x-adobe-dng"),
        item(1, "2025-05-01T12:00:00Z"),
    )

    /** Stands in for the index: photos 1 and 3 show a beach. */
    private fun find(query: String) = runBlocking {
        findItems(items, query, DetailMatcher(ZoneOffset.UTC, Locale.ENGLISH)) { if (it == "beach") setOf(1L, 3L) else emptySet() }
            .map { it.id }
    }

    @Test fun everyWordHasToMatch() {
        assertEquals(listOf(3L, 1L), find("beach"))
        assertEquals(listOf(3L), find("Beach 2026"))
        assertEquals(listOf(3L), find("beach, video"))
        assertEquals(emptyList<Long>(), find("beach december"))
    }

    @Test fun findsDatesFoldersAndKinds() {
        assertEquals(listOf(3L, 2L), find("may 2026"))
        assertEquals(listOf(4L), find("dec"))
        assertEquals(listOf(4L), find("CAFE"))
        assertEquals(listOf(2L), find("raw"))
        assertEquals(listOf(1L), find("favorite"))
    }

    @Test fun nothingTypedFindsNothing() = assertEquals(emptyList<Long>(), find(" , "))
}
