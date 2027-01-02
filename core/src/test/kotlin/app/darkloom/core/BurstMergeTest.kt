package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Merges made-up pictures of a dark wall with patterns on it, seen by a hand that shakes. */
class BurstMergeTest {
    private class View(val right: Float = 0f, val down: Float = 0f, val turn: Float = 0f)

    private val shaking = listOf(View(), View(14.3f, -9.6f, 0.01f), View(-20.4f, 6.2f, -0.006f), View(5.5f, 17.1f, 0.004f), View(-8.8f, -12.7f, 0.012f), View(25.2f, 3.3f, -0.01f))

    /** Brightness of the wall, with soft waves, hard squares and a fine pattern. */
    private fun wall(x: Float, y: Float): Float {
        val square = if ((Math.floorDiv(x.toInt(), 70) + Math.floorDiv(y.toInt(), 50)) % 2 == 0) 18f else 0f
        val odd = if (Math.floorMod(x.toInt() * 7 / 90 + y.toInt() * 5 / 130, 5) == 0) 25f else 0f
        return 40f + 12 * sin(x / 37) + 10 * sin(y / 23 + x / 90) + square + odd + 6 * sin(x / 2.5f)
    }

    private fun tone(view: View, x: Int, y: Int): Float {
        val u = x - WIDTH / 2f
        val v = y - HEIGHT / 2f
        return wall(1000 + u - view.turn * v + view.right, 1000 + v + view.turn * u + view.down)
    }

    private fun frame(
        seed: Int, view: View, grain: Float = 9f, exposure: Float = 1f, isLimited: Boolean = false, blue: Float = 140f, things: (Int, Int) -> Float? = { _, _ -> null },
    ): BurstFrame {
        val random = Random(seed.toLong())
        // Padding at the end of rows and both colours in one buffer, as most phones have it.
        val luma = ByteBuffer.allocateDirect((WIDTH + 32) * HEIGHT)
        val colour = ByteBuffer.allocateDirect((WIDTH + 32) * HEIGHT / 2)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val clean = things(x, y) ?: tone(view, x, y)
            val lit = 255 * LookMath.toEncoded(LookMath.toLinear(clean / 255) * exposure)
            val seen = lit + random.nextGaussian().toFloat() * grain
            luma.put(y * (WIDTH + 32) + x, store(seen, isLimited, 219))
        }
        for (i in 0 until colour.capacity() / 2) {
            colour.put(i * 2, store(blue + random.nextGaussian().toFloat() * grain / 2, isLimited, 224))
            colour.put(i * 2 + 1, store(120 + random.nextGaussian().toFloat() * grain / 2, isLimited, 224))
        }
        val red = colour.duplicate().apply { position(1) }.slice()
        return BurstFrame(luma, WIDTH + 32, colour, red, WIDTH + 32, 2, exposure, isLimited)
    }

    private fun store(tone: Float, isLimited: Boolean, range: Int) =
        (if (isLimited) 16 + tone * range / 255 else tone).roundToInt().coerceIn(0, 255).toByte()

    private fun finish(merge: BurstMerge): IntArray {
        val out = IntArray(WIDTH * HEIGHT)
        assertTrue(merge.finish { y, rows, pixels -> pixels.copyInto(out, y * WIDTH, 0, rows * WIDTH) })
        return out
    }

    private fun light(pixel: Int) = 0.299f * ((pixel shr 16) and 0xFF) + 0.587f * ((pixel shr 8) and 0xFF) + 0.114f * (pixel and 0xFF)

    /** The usual difference from the wall as the first picture shows it, away from the picture's edges. */
    private fun error(merged: IntArray, view: View = View()): Float {
        var sum = 0.0
        var count = 0
        for (y in 40 until HEIGHT - 40) for (x in 40 until WIDTH - 40) {
            val off = light(merged[y * WIDTH + x]) - tone(view, x, y)
            sum += off * off
            count++
        }
        return sqrt(sum / count).toFloat()
    }

    /** Whichever picture was chosen as the base decides the view. */
    private fun leastError(merged: IntArray) = shaking.take(BurstMerge.CHOICE).minOf { error(merged, it) }

    @Test fun aShakenBurstLosesItsGrainAndKeepsItsDetail() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        shaking.forEachIndexed { i, view -> assertTrue("Picture $i", merge.add(frame(i, view))) }
        assertEquals(shaking.size, merge.merged)
        val error = leastError(finish(merge))
        // Sharpening is part of this, as it makes the patterns stronger than they are.
        assertTrue("Off by $error, where one picture is off by 9", error < 4.5f)
    }

    @Test fun somethingThatMovesLeavesNoGhost() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        // A bright block that only the later pictures show.
        shaking.indices.forEach { i ->
            merge.add(frame(i, View()) { x, y -> if (i >= BurstMerge.CHOICE && x in 300..360 && y in 200..260) 150f else null })
        }
        val merged = finish(merge)
        for (y in 205..255 step 10) for (x in 305..355 step 10) {
            val off = abs(light(merged[y * WIDTH + x]) - tone(View(), x, y))
            assertTrue("Off by $off at $x, $y", off < 25)
        }
    }

    /** Black has hardly any grain. That must not make the grain just above it look like movement. */
    @Test fun darkGreyBesideMuchBlackLosesItsGrain() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        fun isGrey(x: Int, y: Int) = x in 80..239 && y / 80 % 2 == 1
        // The wall on the right is there to line the pictures up with.
        repeat(8) { shot ->
            val random = Random(shot + 50L)
            merge.add(frame(shot, View(), grain = 0f, blue = 134f) { x, y ->
                if (x >= 400) null else if (isGrey(x, y)) 8 + random.nextGaussian().toFloat() * 2.5f else 0f
            })
        }
        assertEquals(8, merge.merged)
        val merged = finish(merge)
        val greys = (0 until WIDTH * HEIGHT).filter { isGrey(it % WIDTH, it / WIDTH) && it % WIDTH in 92..227 && it / WIDTH % 80 in 12..67 }
            .map { (merged[it] shr 8) and 0xFF }
        val mean = greys.average()
        val grain = sqrt(greys.sumOf { (it - mean) * (it - mean) } / greys.size)
        assertEquals(8.0, mean, 0.5)
        assertTrue("Grain of $grain, where one picture has 2.5", grain < 0.9)
        // These pictures show black as a dark blue, as stray light in a lens does.
        val blue = (100 until 380 step 7).map { merged[40 * WIDTH + it] and 0xFF }.average()
        assertEquals(0.0, blue, 1.0)
    }

    /** Between two pixels, the curve that keeps detail can go above white and below black. */
    @Test fun aLampBesideBlackStaysWhite() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        repeat(5) { shot ->
            val shift = shot * 0.4f
            merge.add(frame(shot, View(right = shift), grain = 1f) { x, y ->
                val u = x + shift - 300
                // Soft edges, one pixel wide.
                if (y !in 100..299 || u !in -100f..100f) null else 300 * (50.5f - abs(u)).coerceIn(0f, 1f)
            })
        }
        assertEquals(5, merge.merged)
        val merged = finish(merge)
        for (y in 120..280 step 20) for (x in 265..335 step 10) assertEquals(255, (merged[y * WIDTH + x] shr 8) and 0xFF)
    }

    @Test fun aPictureOfSomethingElseIsLeftOut() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        repeat(3) { merge.add(frame(it, View())) }
        assertFalse(merge.add(frame(9, View()) { x, y -> 128 + 100 * sin(x * y / 9000f) }))
        assertEquals(3, merge.merged)
    }

    @Test fun twoPicturesAreTooFew() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        repeat(2) { merge.add(frame(it, View())) }
        assertFalse(merge.finish { _, _, _ -> })
    }

    @Test fun anotherExposureAndLimitedTonesEndUpEqual() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        repeat(3) { merge.add(frame(it, View())) }
        assertTrue(merge.add(frame(3, View(), exposure = 1.5f)))
        assertTrue(merge.add(frame(4, View(), isLimited = true)))
        val merged = finish(merge)
        assertTrue("Off by ${error(merged)}", error(merged) < 4f)
        // Cb 140 and Cr 120 make red 11 darker than the brightness and blue 21 brighter.
        var red = 0.0
        var blue = 0.0
        for (pixel in merged) {
            red += ((pixel shr 16) and 0xFF) - light(pixel)
            blue += (pixel and 0xFF) - light(pixel)
        }
        assertEquals(-11.2, red / merged.size, 2.0)
        // A little more, because the darkest tones are taken for a veil of stray light.
        assertEquals(22.5, blue / merged.size, 2.5)
    }

    @Test fun brighteningAddsLight() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        repeat(3) { merge.add(frame(it, View(), grain = 2f)) }
        val out = IntArray(WIDTH * HEIGHT)
        merge.finish(brightening = 1f) { y, rows, pixels -> pixels.copyInto(out, y * WIDTH, 0, rows * WIDTH) }
        val before = (0 until WIDTH * HEIGHT).map { LookMath.toLinear(tone(View(), it % WIDTH, it / WIDTH) / 255) }.average()
        val after = out.map { LookMath.toLinear(light(it) / 255) }.average()
        assertEquals(2.0, after / before, 0.15)
    }

    @Test fun brighteningKeepsBrightThingsApart() {
        val merge = BurstMerge(WIDTH, HEIGHT)
        repeat(3) { merge.add(frame(it, View(), grain = 2f) { x, _ -> if (x < 200) 200f else if (x < 400) 230f else null }) }
        val out = IntArray(WIDTH * HEIGHT)
        merge.finish(brightening = 1.5f) { y, rows, pixels -> pixels.copyInto(out, y * WIDTH, 0, rows * WIDTH) }
        val (bright, brighter) = listOf(100, 300).map { x -> (100 until 380).map { (out[it * WIDTH + x] shr 8) and 0xFF }.average() }
        assertTrue("$bright and $brighter", bright > 215 && brighter > bright + 6 && brighter < 254)
    }

    @Test fun contrastMakesThingsStandOutAndKeepsTheirColour() {
        fun made(contrast: BurstContrast): IntArray {
            val merge = BurstMerge(WIDTH, HEIGHT)
            // Two greys close to each other, beside a bright area.
            repeat(3) { merge.add(frame(it, View(), grain = 1f) { x, y -> if (x < 300) (if (x / 20 % 2 == 0) 90f else 100f) else if (x < 450) 200f else null }) }
            val out = IntArray(WIDTH * HEIGHT)
            assertTrue(merge.finish(contrast = contrast) { y, rows, pixels -> pixels.copyInto(out, y * WIDTH, 0, rows * WIDTH) })
            return out
        }
        fun IntArray.at(x: Int) = (100 until 380).map { light(this[it * WIDTH + x]) }.average()
        val plain = made(BurstContrast.NONE)
        val strong = made(CameraTuning.GENERAL.nightEnhancedContrast)
        val before = plain.at(150) / plain.at(170)
        val after = strong.at(150) / strong.at(170)
        assertTrue("$before and $after", maxOf(after, 1 / after) > maxOf(before, 1 / before) + 0.03)
        // Hardly any glow beside the dark area. A plain blur would make it about 50.
        assertEquals(strong.at(310), strong.at(375), 8.0)
        // Red and blue keep their share of the light.
        fun IntArray.share(shift: Int) = LookMath.toLinear(((this[240 * WIDTH + 150] shr shift) and 0xFF) / 255f) / LookMath.toLinear((this[240 * WIDTH + 150] shr 8 and 0xFF) / 255f)
        for (shift in listOf(0, 16)) assertEquals(plain.share(shift), strong.share(shift), 0.06f)
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 480
    }
}
