package app.darkloom.core

import kotlinx.serialization.json.Json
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
        val off = Look.TEST.copy(strength = 0f, filter = null).uniforms()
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

    @Test fun shadowsAndHighlightsMoveTheirOwnEnd() {
        val lifted = Look(shadows = 1f).uniforms()
        val lowered = Look(highlights = -1f).uniforms()
        assertTrue(LookMath.apply(grey(60), lifted).red() > 85)
        assertTrue(LookMath.apply(grey(220), lifted).red() < 230)
        assertTrue(LookMath.apply(grey(195), lowered).red() < 170)
        assertTrue(LookMath.apply(grey(35), lowered).red() > 25)
    }

    @Test fun noToneSettingReversesBrightness() {
        for (shadows in listOf(-1f, 0f, 1f)) for (highlights in listOf(-1f, 0f, 1f)) {
            val u = Look(shadows = shadows, highlights = highlights).uniforms()
            val out = (0..255).map { LookMath.apply(grey(it), u).red() }
            assertEquals(out.sorted(), out)
            assertEquals(0 to 255, out.first() to out.last())
        }
    }

    @Test fun vibranceMovesDullColoursMost() {
        val u = Look(vibrance = 1f).uniforms()
        val spread = { c: Int -> c.red() - c.blue() }
        val dull = 0xFF806E60.toInt()
        val vivid = 0xFFC81E14.toInt()
        val dullGain = spread(LookMath.apply(dull, u)).toFloat() / spread(dull)
        val vividGain = spread(LookMath.apply(vivid, u)).toFloat() / spread(vivid)
        assertTrue(dullGain > 1.3f && vividGain < 1.15f)
    }

    @Test fun filterRunsBeforeTheUsersSettings() {
        val mono = Look(saturation = -1f)
        val warm = Look(temperature = 1f, filter = mono)
        val expected = LookMath.apply(LookMath.apply(0xFF2864C8.toInt(), mono.uniforms()), Look(temperature = 1f).uniforms())
        assertTrue(TestChart.difference(expected, LookMath.apply(0xFF2864C8.toInt(), warm.uniforms())) <= 1)
        assertEquals(0f, warm.uniforms().colourKept)
        assertEquals(1f, Look.NEUTRAL.uniforms().colourKept)
    }

    @Test fun aLookSurvivesSavingAndOldFilesStillOpen() {
        assertEquals(Look.TEST, Json.decodeFromString<Look>(Json.encodeToString(Look.TEST)))
        assertEquals(Look(exposure = 1f), Json.decodeFromString<Look>("""{"exposure":1.0}"""))
    }
}
