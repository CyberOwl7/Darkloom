package app.darkloom.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

class LibraryTest {
    private fun item(id: Long, taken: String, folder: Long = 1, favourite: Boolean = false) = MediaItem(
        id = id, isVideo = false, takenMs = Instant.parse(taken).toEpochMilli(), modifiedS = 0, durationMs = 0,
        folderId = folder, folderName = "Folder $folder", isFavourite = favourite, mimeType = "image/jpeg",
    )

    private fun folder(id: Long, path: String, count: Int = 1) = PhoneFolder(id, path.trimEnd('/').substringAfterLast('/'), path, count)

    private val december = item(3, "2026-12-31T23:30:00Z", folder = 2, favourite = true)
    private val earlyDecember = item(2, "2026-12-01T12:00:00Z")
    private val may = item(1, "2026-05-01T12:00:00Z")
    private val library = Library(
        items = listOf(december, earlyDecember, may),
        trash = listOf(item(9, "2026-01-01T00:00:00Z")),
        albumItems = mapOf(7L to setOf(1L, 3L, 404L)),
        albumNames = mapOf(7L to "Trip", 8L to "empty"),
        onPhone = listOf(folder(1, "DCIM/Camera/"), folder(2, "Download/"), folder(3, "Pictures/Secret/")),
        settings = FolderSettings(uses = mapOf(2L to FolderUse.FOLDERS), private = setOf(3L)),
        privateItems = listOf(item(5, "2026-06-01T12:00:00Z", folder = 3)),
    )

    @Test fun eachMonthGetsOneTitle() {
        assertEquals(
            listOf(
                GridEntry.Month(YearMonth.of(2026, 12)), GridEntry.Photo(december), GridEntry.Photo(earlyDecember),
                GridEntry.Month(YearMonth.of(2026, 5)), GridEntry.Photo(may),
            ),
            withMonths(library.items, ZoneOffset.UTC),
        )
    }

    @Test fun monthsFollowThePhonesTimeZone() {
        val first = withMonths(listOf(december), ZoneId.of("Asia/Tokyo")).first()
        assertEquals(GridEntry.Month(YearMonth.of(2027, 1)), first)
    }

    /** The first moment of a month belongs to it, and the moment before does not. */
    @Test fun monthsSplitAtMidnight() {
        val zone = ZoneId.of("America/New_York")
        val photos = listOf(item(2, "2026-12-01T05:00:00Z"), item(1, "2026-12-01T04:59:59Z"))
        assertEquals(
            listOf(
                GridEntry.Month(YearMonth.of(2026, 12)), GridEntry.Photo(photos[0]),
                GridEntry.Month(YearMonth.of(2026, 11)), GridEntry.Photo(photos[1]),
            ),
            withMonths(photos, zone),
        )
    }

    @Test fun scrollerFindsTheMonthAboveAPhoto() {
        val entries = withMonths(library.items, ZoneOffset.UTC)
        assertEquals(YearMonth.of(2026, 12), monthAt(entries, 2))
        assertEquals(YearMonth.of(2026, 5), monthAt(entries, 99))
        assertNull(monthAt(emptyList(), 0))
    }

    @Test fun missingDatesNeverMakeAPhotoOld() {
        assertEquals(5_500, bestDateMs(takenMs = 5_500, addedS = 9, modifiedS = 3))
        assertEquals(3_000, bestDateMs(takenMs = 0, addedS = 9, modifiedS = 3))
        assertEquals(9_000, bestDateMs(takenMs = 0, addedS = 9, modifiedS = 0))
        assertEquals(0, bestDateMs(takenMs = 0, addedS = 0, modifiedS = 0))
    }

    @Test fun placesShowTheRightItems() {
        assertEquals(listOf(december), library.itemsIn(Place.Favourites))
        assertEquals(listOf(earlyDecember, may), library.itemsIn(Place.Folder(1)))
        assertEquals(1, library.itemsIn(Place.Trash).size)
    }

    @Test fun theTimelineLeavesOutAddedFolders() {
        assertEquals(listOf(earlyDecember, may), library.itemsIn(Place.All))
        val added = library.copy(settings = FolderSettings(uses = mapOf(2L to FolderUse.TIMELINE)))
        assertEquals(listOf(december, earlyDecember, may), added.itemsIn(Place.All))
    }

    @Test fun privateItemsAreOnlyInPrivatePlaces() {
        assertEquals(setOf(1L, 2L), library.shownFolders)
        assertEquals(listOf(5L), library.itemsIn(Place.PrivateFolder(3)).map { it.id })
        assertEquals(emptyList<MediaItem>(), library.itemsIn(Place.Folder(3)))
        assertEquals(listOf(Place.PrivateFolder(3)), library.privateAlbums().map { it.place })
        assertEquals(emptyList<PhoneFolder>(), library.suggestions)
    }

    /** A photo that is trashed or hidden stays in its album, so it is back there once restored. */
    @Test fun albumsSkipItemsThatAreNotThere() {
        assertEquals(listOf(december, may), library.itemsIn(Place.UserAlbum(7)))
    }

    @Test fun albumsAreSortedByNameAndMayBeEmpty() {
        assertEquals(listOf("empty" to 0, "Trip" to 2), library.userAlbums().map { it.name to it.count })
    }

    @Test fun foldersPutTheNewestFirst() {
        assertEquals(listOf(Place.Folder(2), Place.Folder(1)), library.folderAlbums().map { it.place })
    }
}
