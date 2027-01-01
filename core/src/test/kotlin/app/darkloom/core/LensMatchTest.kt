package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class LensMatchTest {
    private val random = Random(1)
    private val waves = List(24) { Triple(random.nextFloat() * 30 - 15, random.nextFloat() * 30 - 15, random.nextFloat() * 6) }

    /** A detailed made-up scene. [x] and [y] run from 0 to 1. */
    private fun light(x: Float, y: Float, colour: Int): Float {
        val detail = waves.sumOf { (a, b, c) -> sin(2 * PI * (a * x + b * y) + c + colour * 0.3) }.toFloat() / waves.size
        return (0.15f * 2f.pow(6 * detail)).coerceIn(0.01f, 0.45f)
    }

    /** The scene through a lens that is brighter by [stops] in red, green and blue, with the view moved and enlarged. */
    private fun picture(stops: FloatArray = none, moveX: Float = 0f, moveY: Float = 0f, zoom: Float = 1f) =
        IntArray(WIDTH * HEIGHT) { place ->
            val x = ((place % WIDTH + 0.5f) / WIDTH - 0.5f) / zoom + 0.5f - moveX
            val y = ((place / WIDTH + 0.5f) / HEIGHT - 0.5f) / zoom + 0.5f - moveY
            (0..2).fold(0xFF) { argb, i ->
                val light = (light(x, y, i) * 2f.pow(stops[i])).coerceAtMost(1f)
                (argb shl 8) or (LookMath.toEncoded(light) * 255).roundToInt()
            }
        }

    private val none get() = floatArrayOf(0f, 0f, 0f)
    private val warm = floatArrayOf(0.35f, 0.2f, 0.05f)
    private val hidden = floatArrayOf(-0.35f, -0.2f, -0.05f)
    private val same = picture()
    private val warmer = picture(warm)

    private fun at(frame: Int) = 5_000_000_000L + frame * 33_333_333L

    private var last = IntArray(0)
    private var whileReading = {}

    private fun LensMatch.see(pixels: IntArray, frame: Int): LensMatch.Correction {
        val before = last
        last = pixels
        return next(object : LensMatch.Pictures {
            override fun rough() = IntArray(pixels.size / 4) { pixels[it / (WIDTH / 2) * 2 * WIDTH + it % (WIDTH / 2) * 2] }
            override fun now() = pixels
            override fun before() = before.also { whileReading() }
        }, at(frame))
    }

    /** How many stops brighter a middle tone is drawn. */
    private fun LensMatch.Correction.stops(colour: Int, light: Float = 0.15f): Float {
        val at = LookMath.toEncoded(light) * (Curves.STEPS - 1)
        val low = at.toInt()
        val out = curve[low * 3 + colour] + (curve[(low + 1) * 3 + colour] - curve[low * 3 + colour]) * (at - low)
        return log2(LookMath.toLinear(out) / light)
    }

    private fun assertStops(expected: FloatArray, seen: LensMatch.Correction, tolerance: Float = 0.03f) {
        for (i in 0..2) assertEquals(expected[i], seen.stops(i), tolerance)
    }

    @Test fun aNewLensStartsLikeTheOldOneAndThenLetsGo() {
        val match = LensMatch()
        for (i in 0..5) assertStops(none, match.see(same, i), 0f)
        match.lensChanged(at(6))
        assertStops(hidden, match.see(warmer, 6))
        var last = match.see(warmer, 7)
        for (i in 8..240) {
            val now = match.see(warmer, i)
            for (c in 0..2) assertTrue("It jumped while letting go", abs(now.stops(c) - last.stops(c)) < 0.02f)
            last = now
        }
        assertStops(none, last, 0.01f)
    }

    @Test fun theChangeIsFoundOnTheOtherClock() {
        val sleep = 3_600_000_000_000L
        val match = LensMatch { sleep }
        match.see(same, 0)
        match.lensChanged(at(1) + sleep)
        assertStops(hidden, match.see(warmer, 1))
    }

    @Test fun whileZoomingAJumpIsHiddenBeforeThePhoneReportsIt() {
        val match = LensMatch().apply { isNearChange = true }
        match.see(same, 0)
        assertStops(hidden, match.see(warmer, 1))
        // The late report must not count the same jump twice.
        match.lensChanged(at(1))
        assertStops(floatArrayOf(-0.34f, -0.19f, -0.05f), match.see(warmer, 2))
    }

    @Test fun exposureAdjustedToTheNewLensDoesNotFlash() {
        val match = LensMatch()
        match.see(same, 0)
        match.lensChanged(at(1))
        val darker = picture(floatArrayOf(-1.2f, -1.2f, -1.2f))
        for (i in 1..4) match.see(darker, i)
        assertStops(none, match.see(same, 5), 0.15f)
    }

    @Test fun aLampSwitchedOnIsLeftAlone() {
        val match = LensMatch()
        match.see(same, 0)
        assertStops(none, match.see(picture(floatArrayOf(1f, 1f, 1f)), 1), 0f)
    }

    @Test fun somethingMovingWhileZoomingIsLeftAlone() {
        val match = LensMatch().apply { isNearChange = true }
        match.see(same, 0)
        val bright = picture(floatArrayOf(1f, 1f, 1f))
        val partly = IntArray(same.size) { if (it < same.size / 5) bright[it] else same[it] }
        assertStops(none, match.see(partly, 1), 0.15f)
    }

    @Test fun zoomingByItselfChangesNothing() {
        val match = LensMatch().apply { isNearChange = true }
        for (i in 0..10) assertStops(none, match.see(picture(zoom = 1.05f.pow(i)), i), 0f)
    }

    /** The lenses sit side by side, so the view jumps at the change, here while the zoom moves too. */
    @Test fun aMovedViewIsMovedBackAndThenLetGo() {
        for (zoom in listOf(1f, 1.04f, 0.96f)) {
            val match = LensMatch().apply { isNearChange = true }
            // The phone can report the new lens while the pictures are being compared.
            whileReading = { match.isNearChange = false }
            for (i in 0..60) match.see(same, i)
            val seen = match.see(picture(warm, moveX = 0.006f, moveY = -0.025f, zoom = zoom), 61)
            assertStops(hidden, seen, 0.05f)
            assertEquals(0.006f, seen.x, 0.005f)
            assertEquals(-0.025f, seen.y, 0.005f)
            // What was 1.1 times enlarged looks the same through the closer lens when enlarged that much less.
            assertEquals(1.1f / zoom, seen.zoom, 0.01f)
            match.isNearChange = false
            val after = picture(warm, moveX = 0.006f, moveY = -0.025f, zoom = zoom)
            var last = seen
            for (i in 62..290) {
                val now = match.see(after, i)
                assertTrue("It jumped while letting go", abs(now.y - last.y) < 0.003f && abs(now.zoom - last.zoom) < 0.007f)
                assertTrue("It shows more than there is", abs(now.y) <= (1 - 1 / now.zoom) / 2 + 1e-6f)
                last = now
            }
            assertEquals(0f, last.y, 1e-3f)
            assertEquals(1f, last.zoom, 2e-3f)
        }
    }

    /** The view moves and a bright wall fills more of it, as on a real phone. That is no reason to darken everything. */
    @Test fun aBrightWallComingIntoViewIsNotABrighterLens() {
        fun wall(stops: Float, move: Float) = picture(floatArrayOf(stops, stops, stops), moveX = move).also {
            for (place in it.indices) if (place % WIDTH > WIDTH * (0.5f + move)) {
                val level = (LookMath.toEncoded(0.5f * 2f.pow(stops)) * 255).roundToInt()
                it[place] = (0xFF shl 24) or (level * 0x10101)
            }
        }
        val match = LensMatch().apply { isNearChange = true }
        for (i in 0..60) match.see(wall(0f, 0f), i)
        match.lensChanged(at(61))
        val seen = match.see(wall(0.05f, -0.035f), 61)
        assertStops(floatArrayOf(-0.05f, -0.05f, -0.05f), seen, 0.03f)
        assertEquals(-0.035f, seen.x, 0.006f)
    }

    /** On a real phone two lenses never draw fine detail alike: even lined up, half of all places differ by 0.9 stops. */
    @Test fun aLensThatDrawsDetailDifferentlyIsStillMatched() {
        fun rough(stops: FloatArray, move: Float) = picture(stops, moveY = move).also {
            for (place in it.indices) {
                val light = LookMath.toLinear(((it[place] shr 8) and 0xFF) / 255f) * 2f.pow(random.nextFloat() * 1.2f - 0.6f)
                it[place] = (0xFF shl 24) or ((LookMath.toEncoded(light.coerceAtMost(1f)) * 255).roundToInt() * 0x10101)
            }
        }
        for (isReported in listOf(true, false)) {
            val match = LensMatch().apply { isNearChange = true }
            val old = rough(none, 0f)
            for (i in 0..60) match.see(old, i)
            if (isReported) match.lensChanged(at(61))
            val seen = match.see(rough(floatArrayOf(-0.4f, -0.4f, -0.4f), -0.024f), 61)
            assertStops(floatArrayOf(0.4f, 0.4f, 0.4f), seen, 0.06f)
            assertEquals(-0.024f, seen.y, 0.008f)
        }
    }

    @Test fun picturesThatCannotBeComparedAreLeftAlone() {
        val match = LensMatch()
        match.see(same, 0)
        match.lensChanged(at(1))
        val noise = IntArray(same.size) { (0xFF shl 24) or (random.nextInt(20, 240) * 0x10101) }
        assertStops(none, match.see(noise, 1), 0f)
        // Unless the light is known, as it is when the exposure is set by hand.
        match.lensChanged(at(2), stops = -1.5f)
        assertStops(floatArrayOf(1.5f, 1.5f, 1.5f), match.see(IntArray(same.size) { same[(it * 37) % same.size] }, 2), 0.001f)
    }

    /** Up close, the view moves too far to hide. The light can still be matched. */
    @Test fun aViewThatMovedFarKeepsItsLight() {
        val match = LensMatch().apply { isNearChange = true }
        for (i in 0..60) match.see(same, i)
        match.lensChanged(at(61))
        val seen = match.see(picture(warm, moveX = 0.02f, moveY = -0.2f, zoom = 1.03f), 61)
        assertStops(hidden, seen, 0.06f)
        assertEquals(0f, seen.y, 0f)
    }

    /** Only the lens makes the picture jump in size. The zoom itself has to go on. */
    @Test fun theZoomGoesOnThroughAChange() {
        val match = LensMatch().apply { isNearChange = true; zoomSpeed = log2(1.03f) * 30 }
        for (i in 0..60) match.see(same, i)
        match.lensChanged(at(61))
        assertEquals(1.17f / 1.02f, match.see(picture(zoom = 1.05f), 61).zoom, 0.01f)
        // Too plain to tell the size. That must not hold up the zoom.
        val other = LensMatch().apply { isNearChange = true; zoomSpeed = log2(1.03f) * 30 }
        val wall = IntArray(same.size) { 0x808080 }
        for (i in 0..60) other.see(wall, i)
        other.lensChanged(at(61))
        assertEquals(1.17f, other.see(wall, 61).zoom, 0.001f)
    }

    /** What a Pixel showed from its ultra-wide to its main lens: both the size and the place changed. */
    @Test fun sizeAndPlaceAreHiddenTogetherWhenZoomingIn() {
        val match = LensMatch().apply { isNearChange = true; zoomSpeed = 0.1f }
        for (i in 0..60) match.see(same, i)
        match.lensChanged(at(61))
        val seen = match.see(picture(zoom = 1.049f, moveX = 0.048f), 61)
        assertEquals(1.17f / 1.049f, seen.zoom, 0.01f)
        assertEquals(0.048f, seen.x, 0.008f)
    }

    /** Soft scenes fit nearly as well at the wrong size. */
    @Test fun theSizeIsFoundInASoftScene() {
        // Shows an eighth of the scene, so that everything in it is large.
        fun soft(zoom: Float) = picture(zoom = 8 * zoom)
        for (zoom in listOf(0.95f, 1f, 1.05f)) {
            assertEquals(zoom, LensStep.between(soft(1f), soft(zoom))!!.scale, 0.01f)
        }
    }

    /** What a phone did four pictures after the telephoto lens took over: dark places changed, bright ones did not. */
    @Test fun aChangeOfOnlyTheDarkTonesIsHidden() {
        val match = LensMatch().apply { isNearChange = true }
        match.see(same, 0)
        fun brighter(light: Float) = light * 2f.pow(0.6f * (1 - light / 0.3f).coerceIn(0f, 1f))
        val now = IntArray(same.size) { place ->
            listOf(16, 8, 0).fold(0xFF) { argb, shift ->
                val light = brighter(LookMath.toLinear(((same[place] shr shift) and 0xFF) / 255f))
                (argb shl 8) or (LookMath.toEncoded(light) * 255).roundToInt()
            }
        }
        val seen = match.see(now, 1)
        for (light in listOf(0.05f, 0.1f, 0.2f)) {
            assertEquals(log2(light / brighter(light)), seen.stops(1, brighter(light)), 0.06f)
        }
        assertEquals(0f, seen.stops(1, 0.4f), 0.06f)
    }

    private companion object {
        const val WIDTH = LensMatch.WIDTH
        const val HEIGHT = LensMatch.HEIGHT
    }
}
