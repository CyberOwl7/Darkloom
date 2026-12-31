package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingTest {
    private val w = 400
    private val h = 300

    private fun Framing.map(x: Float, y: Float) = placement(w, h).let { m ->
        (m[0] * x + m[1] * y + m[2]) to (m[3] * x + m[4] * y + m[5])
    }

    private fun assertAt(x: Float, y: Float, actual: Pair<Float, Float>) {
        assertEquals(x, actual.first, 0.01f)
        assertEquals(y, actual.second, 0.01f)
    }

    private val mixed = Framing(turns = 1, flip = true, angle = 12f, left = 0.1f, top = 0.2f, right = 0.7f, bottom = 0.95f)

    @Test fun noFramingIsExact() {
        assertEquals(w to h, Framing().outputSize(w, h))
        // Adding zero turns -0 into 0, which lists treat as different.
        assertEquals(listOf(1f, 0f, 0f, 0f, 1f, 0f), Framing().placement(w, h).map { it + 0f })
    }

    @Test fun turnMovesTheTopLeftToTheTopRight() {
        val turned = Framing().turned()
        assertEquals(h to w, turned.outputSize(w, h))
        assertAt(300f, 0f, turned.map(0f, 0f))
        assertAt(300f, 400f, turned.map(400f, 0f))
    }

    @Test fun turningChangesOnlyTheView() {
        for (start in listOf(Framing(), mixed)) {
            val (x, y) = start.map(50f, 60f)
            val height = (start.bottom - start.top) * start.zoomedFrame().second
            assertAt(height - y, x, start.turned().map(50f, 60f))
            val again = start.turned().turned().turned().turned()
            assertEquals(start.turns, again.turns)
            assertEquals(start.left, again.left, 1e-5f)
            assertEquals(start.bottom, again.bottom, 1e-5f)
        }
    }

    @Test fun flippingMirrorsTheView() {
        for (start in listOf(Framing(), mixed)) {
            val (x, y) = start.map(50f, 60f)
            val width = (start.right - start.left) * start.zoomedFrame().first
            assertAt(width - x, y, start.flipped().map(50f, 60f))
        }
        // A level photo stays at 0 degrees, not -0, which the screen would show.
        assertEquals(Framing(flip = true), Framing().flipped())
    }

    /** The frame's size in output pixels, found from the size of the uncropped output. */
    private fun Framing.zoomedFrame(): Pair<Float, Float> {
        val m = uncropped().placement(w, h)
        // The picture's centre always lands in the middle of the frame.
        return 2 * (m[0] * w / 2 + m[1] * h / 2 + m[2]) to 2 * (m[3] * w / 2 + m[4] * h / 2 + m[5])
    }

    @Test fun straighteningLeavesNoEmptyCorners() {
        for (turns in 0..3) for (angle in listOf(-45f, -20f, 3f, 45f)) {
            val framing = Framing(turns = turns, flip = turns == 2, angle = angle)
            val m = framing.placement(w, h)
            val (outW, outH) = framing.outputSize(w, h)
            val det = m[0] * m[4] - m[1] * m[3]
            for (x in listOf(0, outW)) for (y in listOf(0, outH)) {
                val sx = (m[4] * (x - m[2]) - m[1] * (y - m[5])) / det
                val sy = (m[0] * (y - m[5]) - m[3] * (x - m[2])) / det
                assertTrue("$framing: $sx, $sy", sx in -0.05f..w + 0.05f && sy in -0.05f..h + 0.05f)
            }
        }
    }

    @Test fun aLockedShapeSurvivesDragging() {
        val square = Framing().cropTo(1f, w / h.toFloat())
        assertEquals(h to h, square.outputSize(w, h))
        val relative = 0.75f
        for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) for (d in listOf(-2f, -0.3f, 0.1f, 2f)) {
            val c = square.dragCrop(x, y, d, d, relative)
            assertEquals(relative, (c.right - c.left) / (c.bottom - c.top), 1e-3f)
            assertTrue(c.left >= -1e-6f && c.top >= -1e-6f && c.right <= 1.000001f && c.bottom <= 1.000001f)
            assertTrue(c.right > c.left)
        }
    }

    @Test fun freeDraggingStaysInside() {
        val c = Framing().dragCrop(1, 0, -3f, 0f).dragCrop(0, -1, 0f, 5f)
        assertTrue(c.right > c.left && c.bottom > c.top)
        assertEquals(1f, c.moveCrop(9f, 9f).right, 1e-6f)
    }
}
