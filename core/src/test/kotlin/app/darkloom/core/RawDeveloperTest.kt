package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Takes pictures with a made-up camera, so the right answer is always known. */
class RawDeveloperTest {
    private val plain = RawSettings(noise = 0f, sharpness = 0f)

    @Test fun coloursComeOutAsTheyWere() {
        val patches = listOf(
            doubleArrayOf(0.18, 0.18, 0.18), doubleArrayOf(0.3, 0.1, 0.05), doubleArrayOf(0.05, 0.25, 0.1),
            doubleArrayOf(0.05, 0.1, 0.35), doubleArrayOf(0.5, 0.45, 0.1),
        )
        val dng = Camera().take { x, _ -> patches[x * patches.size / WIDTH] }
        val tone = Tone(white = Camera.GAIN.max().toFloat())
        for (step in listOf(1, 2, 4)) {
            val picture = develop(dng, plain, step)
            for ((i, patch) in patches.withIndex()) {
                val pixel = picture.at((2 * i + 1) * picture.width / (2 * patches.size), picture.height / 2)
                for (c in 0..2) assertEquals("patch $i colour $c", tone.byte(patch[c].toFloat()).toFloat(), pixel[c].toFloat(), 2f)
            }
        }
    }

    @Test fun knowsHowThePhotoWasTaken() {
        val shot = Camera().take { _, _ -> grey(0.1) }.shot
        assertEquals(listOf(0.02, null, 400, 6.9), listOf(shot.seconds, shot.aperture, shot.iso, shot.focalLength))
    }

    @Test fun moreExposureDoublesTheLight() {
        val dark = develop(Camera().take { _, _ -> grey(0.1) }, plain.copy(exposure = 1f))
        val bright = develop(Camera().take { _, _ -> grey(0.2) }, plain)
        assertEquals(bright.at(50, 50)[1].toFloat(), dark.at(50, 50)[1].toFloat(), 1f)
    }

    @Test fun cloudsStayWhiteInsteadOfTurningPink() {
        // From dark to three times more than green can take.
        val picture = develop(Camera().take { x, _ -> grey(3.0 * x / WIDTH) }, plain)
        var before = 0
        for (x in 4 until picture.width - 4) {
            val (r, g, b) = picture.at(x, 40)
            assertTrue("$r $g $b at $x", max(r, max(g, b)) - min(r, min(g, b)) <= 4)
            assertTrue("darker at $x", g >= before - 1)
            before = g
        }
        assertEquals(255, before)
    }

    @Test fun lessExposureShowsDetailInClouds() {
        val photo = Camera().take { x, _ -> grey(if (x < WIDTH / 2) 1.1 else 1.4) }
        val picture = develop(photo, plain.copy(exposure = -1f))
        assertTrue(picture.at(WIDTH * 3 / 4, 40)[1] - picture.at(WIDTH / 4, 40)[1] > 8)
    }

    @Test fun whiteBalanceFollowsTheLight() {
        val photo = Camera().take { _, _ -> grey(0.2) }
        val light = RawDeveloper(photo).asShot
        assertEquals(6500.0, light.kelvin, 150.0)
        val same = develop(photo, plain.copy(kelvin = light.kelvin.toFloat(), tint = light.tint.toFloat())).at(50, 50)
        for (c in 0..2) assertEquals(develop(photo, plain).at(50, 50)[c].toFloat(), same[c].toFloat(), 1f)
        val (warmR, _, warmB) = develop(photo, plain.copy(kelvin = 9000f)).at(50, 50)
        assertTrue(warmR > warmB + 10)
        val (pinkR, pinkG, pinkB) = develop(photo, plain.copy(tint = light.tint.toFloat() + 50)).at(50, 50)
        assertTrue(pinkG < pinkR - 5 && pinkG < pinkB - 5)
    }

    @Test fun lightTemperaturesSurviveTheTripThroughColour() {
        for (kelvin in listOf(2000.0, 3200.0, 5500.0, 10000.0)) for (tint in listOf(-40.0, 0.0, 40.0)) {
            val (x, y, z) = WhitePoint(kelvin, tint).toXyz()
            val back = whitePoint(x / (x + y + z), y / (x + y + z))
            assertEquals(kelvin, back.kelvin, kelvin / 100)
            assertEquals(tint, back.tint, 1.0)
        }
    }

    @Test fun standsUpright() {
        fun corner(orientation: Int): Pair<Picture, String> {
            val photo = Camera(orientation = orientation).take { x, y -> grey(if (x < WIDTH / 2 && y < HEIGHT / 2) 0.8 else 0.1) }
            val picture = develop(photo, plain)
            val (w, h) = picture.width to picture.height
            val bright = listOf("top left" to (9 to 9), "top right" to (w - 9 to 9), "bottom left" to (9 to h - 9), "bottom right" to (w - 9 to h - 9))
                .single { (_, at) -> picture.at(at.first, at.second)[1] > 150 }
            return picture to bright.first
        }
        assertEquals("top left", corner(1).second)
        assertEquals("bottom right", corner(3).second)
        assertEquals("top right", corner(6).second)
        assertEquals("bottom left", corner(8).second)
        assertEquals(CROP_HEIGHT to CROP_WIDTH, corner(6).first.let { it.width to it.height })
    }

    @Test fun brightensTheLensesDarkEdges() {
        val picture = develop(Camera(darkEdges = true).take { _, _ -> grey(0.2) }, plain)
        val values = (0 until picture.width step 7).map { picture.at(it, 20)[1] }
        assertTrue("$values", values.max() - values.min() <= 3)
    }

    @Test fun straightensWhatTheLensBends() {
        // A disc in the middle of a lens that shows everything a tenth smaller.
        val disc = { size: Double -> { x: Int, y: Int -> grey(if (hypot(x + 0.5 - WIDTH / 2, y + 0.5 - HEIGHT / 2) < size) 0.8 else 0.05) } }
        fun width(picture: Picture) = (0 until picture.width).count { picture.at(it, picture.height / 2)[1] > 140 }
        val straight = develop(Camera(stretch = listOf(1.0)).take(disc(90.0)), plain)
        val bent = develop(Camera(stretch = listOf(0.9)).take(disc(81.0)), plain)
        assertEquals(180f, width(straight).toFloat(), 2f)
        assertEquals(180f, width(bent).toFloat(), 2f)
        assertEquals(90f, width(develop(Camera(stretch = listOf(0.9)).take(disc(81.0)), plain, step = 2)).toFloat(), 2f)
    }

    @Test fun straightensEachColourByItself() {
        val scene = { x: Int, y: Int -> doubleArrayOf(0.002 * x, 0.002 * y, 0.3) }
        fun colours(vararg stretch: Double) = develop(Camera(stretch = stretch.toList()).take(scene), plain).at(40, 60)
        assertEquals(colours(0.9), colours(0.9, 0.9, 0.9))
        // The camera's own colours mix a little on the way to the screen, so only the largest change is certain.
        val (red, green, _) = colours(0.9)
        val (otherRed, otherGreen, _) = colours(1.0, 0.9, 0.9)
        assertTrue("$red to $otherRed, $green to $otherGreen", abs(red - otherRed) > 2 * abs(green - otherGreen) + 3)
    }

    @Test fun removesNoiseButKeepsEdges() {
        val photo = Camera(noise = 0.0004).take { x, _ -> grey(if (x < WIDTH / 2) 0.1 else 0.5) }
        fun roughness(picture: Picture): Double {
            val values = (20 until 120).flatMap { x -> (20 until 120).map { y -> picture.at(x, y)[0].toDouble() } }
            val mean = values.average()
            return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
        }
        val before = develop(photo, plain)
        val after = develop(photo, plain.copy(noise = 0.5f))
        assertTrue("${roughness(before)} to ${roughness(after)}", roughness(after) < roughness(before) / 2)
        val edge = WIDTH / 2 - CROP
        assertTrue(after.at(edge + 4, 99)[1] - after.at(edge - 5, 99)[1] > 60)
        // Tiles must not show as lines.
        val clean = develop(Camera().take { x, y -> grey(0.1 + 0.3 * x / WIDTH + 0.1 * y / HEIGHT) }, RawSettings(noise = 1f, sharpness = 1f))
        for (x in 300 until 340) assertTrue(abs(clean.at(x + 1, 50)[1] - clean.at(x, 50)[1]) <= 2)
    }

    @Test fun leavesOtherFilesToAndroid() {
        assertNull(Dng.read(ByteBuffer.wrap(ByteArray(0))))
        assertNull(Dng.read(ByteBuffer.wrap(ByteArray(5000) { it.toByte() })))
        assertNull(Dng.read(Camera(compression = 7).file { _, _ -> grey(0.1) }))
        val whole = Camera().file { _, _ -> grey(0.1) }
        assertNotNull(Dng.read(whole))
        for (length in 1 until whole.limit() step 1999) assertNull(Dng.read(whole.duplicate().limit(length)))
    }

    private fun grey(light: Double) = doubleArrayOf(light, light, light)

    private class Picture(val width: Int, val height: Int, val pixels: IntArray) {
        fun at(x: Int, y: Int) = pixels[y * width + x].let { listOf(it shr 16 and 255, it shr 8 and 255, it and 255) }
    }

    private fun develop(dng: Dng, settings: RawSettings, step: Int = 1): Picture {
        val developer = RawDeveloper(dng)
        val (width, height) = developer.size(step)
        val pixels = IntArray(width * height)
        val colour = developer.colour(settings)
        developer.tiles(settings, step) { tile ->
            val piece = colour.develop(tile)
            for (row in 0 until piece.height) {
                System.arraycopy(piece.pixels, row * piece.width, pixels, (piece.y + row) * width + piece.x, piece.width)
            }
        }
        assertTrue("A tile is missing", pixels.all { it ushr 24 == 255 })
        return Picture(width, height, pixels)
    }

    private class Camera(
        private val orientation: Int = 1,
        private val darkEdges: Boolean = false,
        /** One for all colours, or one for each. */
        private val stretch: List<Double>? = null,
        private val noise: Double = 0.0,
        private val compression: Int = 1,
    ) {
        fun take(scene: (Int, Int) -> DoubleArray) = Dng.read(file(scene))!!

        private fun edge(x: Double, y: Double) = 1 + 1.5 * (abs(x - 0.5) + abs(y - 0.5))

        /** Writes what this camera sees of [scene], which gives linear sRGB light for a sensor pixel. */
        fun file(scene: (Int, Int) -> DoubleArray): ByteBuffer {
            val random = Random(1)
            val sensor = ByteBuffer.allocate(WIDTH * HEIGHT * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
                val colour = PATTERN[y % 2 * 2 + x % 2]
                val seen = FROM_SCREEN.times3(scene(x, y))[colour]
                val dimmed = if (darkEdges) seen / edge((x + 0.5) / WIDTH, (y + 0.5) / HEIGHT) else seen
                val noisy = dimmed + random.nextGaussian() * sqrt(noise * dimmed)
                sensor.putShort((256 + noisy * (4095 - 256)).toInt().coerceIn(0, 4095).toShort())
            }
            val tags = sortedMapOf<Int, Pair<Int, ByteArray>>(
                254 to long(0), 256 to long(WIDTH), 257 to long(HEIGHT), 258 to short(16), 259 to short(compression),
                262 to short(32803), 274 to short(orientation), 277 to short(1), 278 to long(HEIGHT),
                33421 to short(2, 2), 33422 to (1 to byteArrayOf(1, 2, 0, 1)),
                33434 to fractions(0.02), 34855 to short(400), 37386 to fractions(6.9),
                50713 to short(2, 2), 50714 to short(256, 256, 256, 256), 50717 to short(4095),
                50719 to long(CROP, CROP), 50720 to long(CROP_WIDTH, CROP_HEIGHT),
                50721 to fractions(*TO_CAMERA), 50728 to fractions(*NEUTRAL), 50778 to short(21),
                51041 to doubles(noise, 0.0),
            )
            if (darkEdges) {
                val side = 21
                val maps = List(4) { corner ->
                    bytes {
                        for (n in listOf(corner / 2, corner % 2, HEIGHT, WIDTH, 0, 1, 2, 2, side, side)) putInt(n)
                        for (n in listOf(1.0 / (side - 1), 1.0 / (side - 1), 0.0, 0.0)) putDouble(n)
                        putInt(1)
                        for (r in 0 until side) for (c in 0 until side) putFloat(edge(c / (side - 1.0), r / (side - 1.0)).toFloat())
                    }
                }
                tags[51009] = corrections(9, maps)
            }
            if (stretch != null) tags[51022] = corrections(1, listOf(bytes {
                putInt(stretch.size)
                for (one in stretch) for (n in listOf(one, 0.0, 0.0, 0.0, 0.0, 0.0)) putDouble(n)
                for (n in listOf(0.5, 0.5)) putDouble(n)
            }))
            return write(tags, sensor.array())
        }

        private fun corrections(kind: Int, all: List<ByteArray>) = 7 to bytes {
            putInt(all.size)
            for (one in all) {
                for (n in listOf(kind, 0x01030000, 0, one.size)) putInt(n)
                put(one)
            }
        }

        private fun bytes(order: ByteOrder = ByteOrder.BIG_ENDIAN, fill: ByteBuffer.() -> Unit): ByteArray {
            val buffer = ByteBuffer.allocate(20000).order(order).apply(fill)
            return buffer.array().copyOf(buffer.position())
        }

        private fun short(vararg v: Int) = 3 to bytes(ByteOrder.LITTLE_ENDIAN) { v.forEach { putShort(it.toShort()) } }
        private fun long(vararg v: Int) = 4 to bytes(ByteOrder.LITTLE_ENDIAN) { v.forEach { putInt(it) } }
        private fun doubles(vararg v: Double) = 12 to bytes(ByteOrder.LITTLE_ENDIAN) { v.forEach { putDouble(it) } }
        private fun fractions(vararg v: Double) = 10 to bytes(ByteOrder.LITTLE_ENDIAN) {
            v.forEach { putInt((it * 1_000_000).toInt()).putInt(1_000_000) }
        }

        private fun write(tags: Map<Int, Pair<Int, ByteArray>>, sensor: ByteArray): ByteBuffer {
            val sizes = mapOf(1 to 1, 3 to 2, 4 to 4, 7 to 1, 10 to 8, 12 to 8)
            val all = tags + (273 to long(0))
            val start = 8 + 2 + all.size * 12 + 4
            val large = ByteArrayOutputStream()
            val places = all.toSortedMap().mapValues { (_, tag) ->
                if (tag.second.size <= 4) 0 else (start + large.size()).also { large.write(tag.second) }
            }
            val file = ByteBuffer.allocate(start + large.size() + sensor.size).order(ByteOrder.LITTLE_ENDIAN)
            file.put("II".toByteArray()).putShort(42).putInt(8).putShort(all.size.toShort())
            for ((number, tag) in all.toSortedMap()) {
                file.putShort(number.toShort()).putShort(tag.first.toShort()).putInt(tag.second.size / sizes.getValue(tag.first))
                when {
                    number == 273 -> file.putInt(start + large.size())
                    tag.second.size <= 4 -> file.put(tag.second.copyOf(4))
                    else -> file.putInt(places.getValue(number))
                }
            }
            file.putInt(0).put(large.toByteArray()).put(sensor)
            file.flip()
            return file
        }

        companion object {
            /** Green, blue, red, green, like the Pixel's. */
            val PATTERN = intArrayOf(1, 2, 0, 1)
            private val TO_CAMERA = doubleArrayOf(0.75, -0.20, -0.09, -0.40, 1.25, 0.15, -0.05, 0.20, 0.60)
            private val SRGB_TO_XYZ = doubleArrayOf(0.4124, 0.3576, 0.1805, 0.2126, 0.7152, 0.0722, 0.0193, 0.1192, 0.9505)
            private val RAW_NEUTRAL = (TO_CAMERA * SRGB_TO_XYZ).times3(doubleArrayOf(1.0, 1.0, 1.0))
            val NEUTRAL = DoubleArray(3) { RAW_NEUTRAL[it] / RAW_NEUTRAL.max() }
            val GAIN = NEUTRAL.map { 1 / it }
            /** Scaled so that white just fills the strongest colour. */
            private val FROM_SCREEN = (TO_CAMERA * SRGB_TO_XYZ).let { m -> DoubleArray(9) { m[it] / RAW_NEUTRAL.max() } }
        }
    }

    private companion object {
        const val WIDTH = 400
        const val HEIGHT = 300
        const val CROP = 8
        const val CROP_WIDTH = WIDTH - 2 * CROP
        const val CROP_HEIGHT = HEIGHT - 2 * CROP
    }
}
