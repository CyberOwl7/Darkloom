package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class HlgBrightnessTest {
    @Test fun whiteLooksWhiteAgain() {
        val before = HlgBrightness.WHITE.pow(1 / HlgBrightness.GAMMA)
        assertEquals(0.52f, before, 0.01f)
        assertEquals(0.92f, HlgBrightness.apply(before), 0.02f)
    }

    @Test fun highlightsStayApart() {
        val steps = (0..255).map { HlgBrightness.apply(it / 255f) }
        assertEquals(0f, steps.first(), 0f)
        assertEquals(1f, steps.last(), 0.01f)
        assertTrue(steps.zipWithNext().all { (a, b) -> b > a })
    }
}
