package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream

class JpegPaddingTest {
    @get:Rule val folder = TemporaryFolder()

    private val photo = ByteArray(1_000) { (it % 200 + 1).toByte() } + byteArrayOf(0, 0, 0xFF.toByte(), 0xD9.toByte())

    private fun end(bytes: ByteArray): Long? {
        val file = File(folder.root, "photo.jpg").apply { writeBytes(bytes) }
        return FileInputStream(file).use { endOfPaddedJpeg(it.channel) }
    }

    @Test fun emptySpaceAfterAPhotoIsFound() {
        for (size in listOf(1, 500, 64 * 1024, 64 * 1024 - 1_003, 300_000)) {
            assertEquals(photo.size.toLong(), end(photo + ByteArray(size)))
        }
    }

    @Test fun everythingElseIsLeftAlone() {
        val cutShort = photo.copyOf(900) + ByteArray(5_000)
        val withMore = photo + ByteArray(10) + byteArrayOf(1, 2, 3)
        for (bytes in listOf(photo, cutShort, withMore, ByteArray(70_000), ByteArray(0))) {
            assertNull(end(bytes))
        }
    }
}
