package app.darkloom.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class RawFilesTest {
    @Test
    fun rowsLoseTheirPadding() {
        // The last row of a camera's picture has no padding.
        val source = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 0, 0, 5, 6, 7, 8))
        val packed = packRows(source, rowStride = 6, rowBytes = 4, rows = 2)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), packed.array())
        assertEquals(8, packed.remaining())
    }

    @Test
    fun turnsBecomeExifOrientations() {
        assertEquals(listOf(1, 6, 3, 8), listOf(0, 90, 180, 270).map(::exifOrientation))
    }
}
