package app.darkloom.camera

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class FrameReaderTest {
    @Test fun leavesOutTheSpaceBetweenRowsAndPixels() {
        val wanted = byteArrayOf(1, 2, 3, 4, 5, 6)
        // Cameras leave the space out after the last row.
        assertArrayEquals(wanted, withoutGaps(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 0, 0, 4, 5, 6)), 5, 1, 3, 2))
        assertArrayEquals(wanted, withoutGaps(ByteBuffer.wrap(byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0, 5, 0, 6)), 6, 2, 3, 2))
    }
}
