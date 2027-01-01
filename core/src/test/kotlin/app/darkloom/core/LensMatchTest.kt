package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

class LensMatchTest {
    private val random = Random(1)
    private val scene = FloatArray(3072 * 3) { 0.05f + 0.3f * random.nextFloat() }

    /** The scene through a lens that is brighter by [stops] in red, green and blue. */
    private fun picture(vararg stops: Float) = IntArray(scene.size / 3) { place ->
        (0..2).fold(0xFF) { argb, i ->
            val light = (scene[place * 3 + i] * 2f.pow(stops[i])).coerceAtMost(1f)
            (argb shl 8) or (LookMath.toEncoded(light) * 255).roundToInt()
        }
    }

    private val same = picture(0f, 0f, 0f)
    private val warmer = picture(0.35f, 0.2f, 0.05f)

    private fun at(frame: Int) = 5_000_000_000L + frame * 33_333_333L

    private fun assertStops(expected: FloatArray, gain: FloatArray, tolerance: Float = 0.03f) {
        for (i in 0..2) assertEquals(expected[i], log2(gain[i]), tolerance)
    }

    private val none = floatArrayOf(0f, 0f, 0f)

    @Test fun aNewLensStartsLikeTheOldOneAndThenLetsGo() {
        val match = LensMatch()
        for (i in 0..5) assertStops(none, match.gainFor(same, at(i)), 0f)
        match.lensChanged(at(6))
        assertStops(floatArrayOf(-0.35f, -0.2f, -0.05f), match.gainFor(warmer, at(6)))
        var last = match.gainFor(warmer, at(7))
        for (i in 8..240) {
            val gain = match.gainFor(warmer, at(i))
            for (c in 0..2) assertTrue("It jumped while letting go", abs(log2(gain[c] / last[c])) < 0.02f)
            last = gain
        }
        assertStops(none, last, 0.01f)
    }

    @Test fun theChangeIsFoundOnTheOtherClock() {
        val sleep = 3_600_000_000_000L
        val match = LensMatch { sleep }
        match.gainFor(same, at(0))
        match.lensChanged(at(1) + sleep)
        assertStops(floatArrayOf(-0.35f, -0.2f, -0.05f), match.gainFor(warmer, at(1)))
    }

    @Test fun whileZoomingAJumpIsHiddenBeforeThePhoneReportsIt() {
        val match = LensMatch().apply { isZooming = true }
        match.gainFor(same, at(0))
        assertStops(floatArrayOf(-0.35f, -0.2f, -0.05f), match.gainFor(warmer, at(1)))
        // The late report must not count the same jump twice.
        match.lensChanged(at(1))
        assertStops(floatArrayOf(-0.34f, -0.19f, -0.05f), match.gainFor(warmer, at(2)))
    }

    @Test fun exposureAdjustedToTheNewLensDoesNotFlash() {
        val match = LensMatch()
        match.gainFor(same, at(0))
        match.lensChanged(at(1))
        val darker = picture(-1.2f, -1.2f, -1.2f)
        for (i in 1..4) match.gainFor(darker, at(i))
        assertStops(none, match.gainFor(same, at(5)), 0.15f)
    }

    @Test fun aLampSwitchedOnIsLeftAlone() {
        val match = LensMatch()
        match.gainFor(same, at(0))
        assertStops(none, match.gainFor(picture(1f, 1f, 1f), at(1)), 0f)
    }

    @Test fun somethingMovingWhileZoomingIsLeftAlone() {
        val match = LensMatch().apply { isZooming = true }
        match.gainFor(same, at(0))
        val bright = picture(1f, 1f, 1f)
        val partly = IntArray(same.size) { if (it < same.size / 3) bright[it] else same[it] }
        assertStops(none, match.gainFor(partly, at(1)), 0f)
    }

    @Test fun aGainMultipliesLight() {
        val plain = Look(exposure = 1f).uniforms()
        val stage = plain.withGain(floatArrayOf(0.5f, 1f, 2f)).stages.first()
        assertEquals(plain.stages.first().gainR * 0.5f, stage.gainR, 1e-6f)
        assertEquals(plain.stages.first().gainB * 2f, stage.gainB, 1e-6f)
    }
}
