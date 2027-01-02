package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlowTest {
    private fun grey(tone: Int) = (0xFF shl 24) or (tone shl 16) or (tone shl 8) or tone

    /** Google's camera gave a similar photo 0.72 stops in its brightest hundredth and 0.62 in its brightest quarter. */
    @Test fun aNightSceneGlowsInItsBrightParts() {
        val night = Scene.of(IntArray(1000) { grey(if (it < 500) 20 else if (it < 980) 60 else 180) })
        assertEquals(0.8f, Glow.stops(night), 0.001f)
        assertEquals(1f, Glow.share(grey(180)), 0.001f)
        assertTrue(Glow.share(grey(60)) in 0.3f..0.8f)
        assertTrue(Glow.share(grey(10)) < 0.05f)
    }

    @Test fun aBrightSceneDoesNot() = assertEquals(0f, Glow.stops(Scene.of(IntArray(1000) { grey(120) })), 0f)
}
