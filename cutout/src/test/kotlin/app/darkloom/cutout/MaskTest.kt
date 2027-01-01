package app.darkloom.cutout

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MaskTest {
    @Test fun averagesOnlyWhatIsInsideThePicture() {
        val line = floatArrayOf(1f, 2f, 3f, 4f, 5f)
        assertArrayEquals(floatArrayOf(1.5f, 2f, 3f, 4f, 4.5f), boxAverage(line, 5, 1, 1), 1e-6f)
        assertArrayEquals(FloatArray(5) { 3f }, boxAverage(line, 5, 1, 9), 1e-6f)
        assertArrayEquals(floatArrayOf(1.5f, 2f, 3f, 4f, 4.5f), boxAverage(line, 1, 5, 1), 1e-6f)
    }

    @Test fun edgesMoveToThePhotosEdge() {
        val width = 64
        val height = 16
        // The photo changes from dark to light at 32, but the mask is a soft slope around it.
        val light = FloatArray(width * height) { if (it % width < 32) 0.2f else 0.8f }
        val soft = Mask(width, height, FloatArray(width * height) { ((it % width - 26) / 12f).coerceIn(0f, 1f) })
        val sharp = followEdges(soft, light, radius = 8)
        fun step(mask: Mask) = mask.values[8 * width + 32] - mask.values[8 * width + 31]
        assertTrue("before ${step(soft)}, after ${step(sharp)}", step(sharp) > 5 * step(soft))
        assertTrue(sharp.values[8 * width] < 0.05f && sharp.values[8 * width + 63] > 0.95f)
    }

    @Test fun anEvenMaskStaysEven() {
        val flat = followEdges(Mask(20, 20, FloatArray(400) { 0.4f }), FloatArray(400) { it / 400f }, radius = 3)
        assertTrue(flat.values.all { abs(it - 0.4f) < 1e-3f })
    }

    @Test fun resizingKeepsTheSidesApart() {
        val large = Mask(2, 2, floatArrayOf(0f, 1f, 0f, 1f)).resized(8, 4)
        assertEquals(0f, large.values.first(), 1e-6f)
        assertEquals(1f, large.values.last(), 1e-6f)
    }

    @Test fun findsTheSubjectsBoxOrNone() {
        val values = FloatArray(30)
        values[1 * 6 + 2] = 1f
        values[3 * 6 + 4] = 0.5f
        assertEquals(Mask.Box(2, 1, 5, 4), Mask(6, 5, values).bounds())
        assertNull(Mask(6, 5, FloatArray(30)).bounds())
        assertNull(Mask(6, 5, FloatArray(30) { 0.1f }).stretched())
    }

    @Test fun faintPiecesAreNoClearSubject() {
        fun mask(solid: Int) = Mask(20, 10, FloatArray(200) { if (it < solid) 0.9f else if (it < 100) 0.4f else 0f })
        assertTrue(mask(solid = 25).isClear())
        assertFalse(mask(solid = 15).isClear())
    }

    @Test fun removesHaze() {
        val clear = Mask(3, 1, floatArrayOf(0.04f, 0.5f, 0.96f)).withoutHaze()
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), clear.values, 1e-6f)
    }

    @Test fun coloursAreGroupedByChannel() {
        val input = SubjectModel.toInput(intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()))
        assertEquals((1 - 0.485f) / 0.229f, input[0], 1e-5f)
        assertEquals((0 - 0.485f) / 0.229f, input[1], 1e-5f)
        assertEquals((1 - 0.406f) / 0.225f, input[5], 1e-5f)
    }
}
