package app.darkloom.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldersTest {
    @Test fun onlyCamerasFillTheTimeline() {
        val camera = listOf(
            "DCIM/Camera/", "DCIM/Camera/Raw/", "DCIM/100ANDRO/", "DCIM/OpenCamera/", "DCIM/Darkloom/", "Pictures/Darkloom/",
            "Movies/Darkloom/",
        )
        val other = listOf(
            "", "DCIM/", "DCIM/Screenshots/", "DCIM/Facebook/", "Pictures/", "Pictures/Screenshots/", "Pictures/DarkloomTest/",
            "Download/", "Download/DCIM/Camera/", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/",
        )
        for (path in camera) assertTrue(path, holdsCameraPhotos(path))
        for (path in other) assertFalse(path, holdsCameraPhotos(path))
    }

    @Test fun suggestsFullFoldersAndNoClutter() {
        val whatsApp = "Android/media/com.whatsapp/WhatsApp/Media"
        val paths = listOf(
            "DCIM/Camera/", "Download/", "Pictures/Screenshots/", "$whatsApp/WhatsApp Images/", "$whatsApp/WhatsApp Images/Sent/",
            "$whatsApp/WhatsApp Stickers/", "Music/Covers/", "Pictures/Secret/", "Pictures/Added/", "Pictures/Empty/",
        )
        val folders = paths.mapIndexed { i, path -> PhoneFolder(i.toLong(), path, path, if ("Empty" in path) 0 else 10 + i) }
        val settings = FolderSettings(uses = mapOf(8L to FolderUse.FOLDERS), private = setOf(7L))
        assertEquals(listOf(3L, 2L, 1L), settings.suggestions(folders).map { it.id })
    }

    @Test fun privateWinsAndIsUndoneWithoutLosingTheChoice() {
        val folder = PhoneFolder(1, "Camera", "DCIM/Camera/", 1)
        val hidden = FolderSettings(private = setOf(1))
        assertFalse(hidden.isShown(folder))
        assertTrue(hidden.copy(private = emptySet()).isShown(folder))
        assertEquals(FolderUse.TIMELINE, hidden.useOf(folder))
    }
}
