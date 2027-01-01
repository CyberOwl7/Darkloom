package app.darkloom.photoeditor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class FillFitTest {
    private val side = 128
    private val hole = BooleanArray(side * side) { hypot(it % side - 60f, it / side - 70f) < 30 }

    /** A sky that gets lighter towards the bottom. */
    private val sky = IntArray(side * side) { grey(100 + it / side / 4) }

    private fun grey(level: Int) = 0xFF shl 24 or (level shl 16) or (level shl 8) or level

    private fun ring(radius: Float, gap: Boolean = false) = FloatArray(side * side) {
        val x = it % side - 64
        val y = it / side - 64
        if (gap && x > 0 && abs(y) < 4) 0f else (4 - abs(hypot(x.toFloat(), y.toFloat()) - radius)).coerceIn(0f, 1f)
    }

    private fun middle(cover: FloatArray) = cover[64 * side + 64]

    @Test fun aStepInASmoothSkyDisappears() {
        assertSky(level(sky, IntArray(sky.size) { if (hole[it]) sky[it] + 0x050403 else sky[it] }, hole, side))
    }

    @Test fun aFillThatFitsStaysTheSame() {
        assertSky(level(sky, sky.copyOf(), hole, side))
        val plain = IntArray(sky.size) { grey(90) }
        assertArrayEquals(plain, level(plain, plain.copyOf(), hole, side))
        assertArrayEquals("Nothing around it to compare with", sky, level(sky, sky.copyOf(), BooleanArray(hole.size) { true }, side))
    }

    /** Within one level, because the two sides of an edge differ a little in this sky anyway. */
    private fun assertSky(result: IntArray) {
        for (i in sky.indices) for (shift in listOf(0, 8, 16)) {
            assertEquals("pixel $i", (sky[i] shr shift and 255).toFloat(), (result[i] shr shift and 255).toFloat(), 1f)
        }
    }

    @Test fun anObjectsEdgeIsNotEvenedOut() {
        val filled = IntArray(sky.size) { if (hole[it]) grey(200) else sky[it] }
        assertArrayEquals(filled, level(sky, filled, hole, side))
    }

    @Test fun aSmallRingIsFilledWithoutASeam() {
        val cover = ring(20f)
        fillEnclosed(cover, side, 2000f)
        for (i in cover.indices) if (hypot(i % side - 64f, i / side - 64f) < 22) assertEquals("pixel $i", 1f, cover[i], 0f)
        assertEquals(0f, cover[0], 0f)
    }

    @Test fun aLargeOrOpenRingStaysARing() {
        for (ring in listOf(ring(40f), ring(20f, gap = true))) {
            val before = ring.copyOf()
            fillEnclosed(ring, side, 2000f)
            assertArrayEquals(before, ring, 0f)
            assertEquals(0f, middle(ring), 0f)
            assertTrue(ring.any { it == 1f })
        }
    }
}
