package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    private fun Int.red() = (this shr 16) and 0xFF
    private fun Int.green() = (this shr 8) and 0xFF
    private fun Int.blue() = this and 0xFF

    @Test fun neutralLookChangesNothing() {
        for (colour in TestChart.patches) {
            assertTrue(TestChart.difference(colour, LookMath.apply(colour, Look.NEUTRAL.uniforms())) <= 1)
        }
    }

    @Test fun zeroStrengthChangesNothing() {
        val off = Look.TEST.copy(strength = 0f).uniforms()
        for (colour in TestChart.patches) assertEquals(colour, LookMath.apply(colour, off))
    }

    @Test fun oneStopDoublesLinearLight() {
        val out = LookMath.apply(grey(100), Look(exposure = 1f).uniforms())
        val expected = LookMath.toEncoded(2 * LookMath.toLinear(100 / 255f)) * 255
        assertEquals(expected, out.red().toFloat(), 1f)
    }

    @Test fun warmthRaisesRedAndLowersBlue() {
        val out = LookMath.apply(grey(128), Look(temperature = 1f).uniforms())
        assertTrue(out.red() > 128 && out.blue() < 128)
    }

    @Test fun minimumSaturationIsGrey() {
        val out = LookMath.apply(0xFF2864C8.toInt(), Look(saturation = -1f).uniforms())
        assertEquals(out.red(), out.green())
        assertEquals(out.green(), out.blue())
    }

    @Test fun chartMeasuresItsOwnReferenceAsPerfect() {
        val uniforms = Look.TEST.uniforms()
        val rendered = TestChart.pixels().map { LookMath.apply(it, uniforms) }.toIntArray()
        assertEquals(0, TestChart.worstError(rendered, Look.TEST))
        assertTrue("The test look must be visible", TestChart.worstError(TestChart.pixels(), Look.TEST) > 40)
    }

    @Test fun bothShadersShareOneBody() {
        val body = { s: String -> s.substringAfter("precision highp float;") }
        assertEquals(
            body(LookShader.fragment(LookShader.Input.TEXTURE_2D)),
            body(LookShader.fragment(LookShader.Input.EXTERNAL)),
        )
    }
}
