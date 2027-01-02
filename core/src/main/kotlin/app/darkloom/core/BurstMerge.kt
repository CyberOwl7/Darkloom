package app.darkloom.core

import java.nio.ByteBuffer
import java.util.stream.IntStream
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One picture of a burst, laid out as Android's YUV_420_888. The buffers are only read while [BurstMerge.add] runs. */
class BurstFrame(
    val y: ByteBuffer,
    val yRowStride: Int,
    val u: ByteBuffer,
    val v: ByteBuffer,
    val uvRowStride: Int,
    val uvPixelStride: Int,
    /** How much light the picture got: ISO times seconds. */
    val exposure: Float,
    /** Whether the tones run from 16 to 235 instead of 0 to 255. */
    val isLimited: Boolean = false,
)

/**
 * Merges several pictures of a dark scene, taken by hand one after another, into one with less grain. Each picture is
 * lined up with the sharpest of the first [CHOICE], and is left out wherever something moved.
 *
 * The pictures need the sRGB tone curve, the same colours and, as far as possible, no noise reduction or sharpening.
 * [width] and [height] are even and at least 256. Use it for one photo, from one thread at a time. It uses every
 * processor core and, for 12 megapixels, about 170 MB.
 */
class BurstMerge(private val width: Int, private val height: Int) {
    private val first = mutableListOf<Plain>()
    private var base: Base? = null
    /** Pictures in the merged photo so far. */
    var merged = 0
        private set

    /** Returns false if the picture could not be lined up, or there are [MOST] already. Nothing else changes then. */
    fun add(frame: BurstFrame): Boolean {
        if (merged == MOST) return false
        val plain = Plain(frame, width, height)
        val base = base
        if (base != null) return base.merge(plain)
        first += plain
        if (first.size == CHOICE) begin()
        return true
    }

    private fun begin() {
        val sharpest = first.maxByOrNull { it.sharpness() } ?: return
        val base = Base(sharpest).also { base = it }
        merged = 1
        while (first.isNotEmpty()) {
            val next = first.removeAt(0)
            if (next !== sharpest) base.merge(next)
        }
    }

    /**
     * Gives the finished photo to [onRows] as opaque sRGB pixels, from the top down, a few rows at a time: the first
     * row's number, how many there are, and the pixels, which change after the call. [brightening] is in stops.
     * Returns false, without any rows, if fewer than [FEWEST] pictures could be merged.
     */
    fun finish(brightening: Float = 0f, contrast: BurstContrast = BurstContrast.NONE, onRows: (y: Int, rows: Int, pixels: IntArray) -> Unit): Boolean {
        if (base == null) begin()
        if (merged < FEWEST) return false
        checkNotNull(base).finish(brightening, contrast, onRows)
        return true
    }

    private inner class Base(picture: Plain) {
        private val exposure = picture.exposure
        private val steps = Steps.of(picture.luma, width, height, FloatArray(256) { it.toFloat() })
        /** Needed until the first other picture shows how much grain there is. */
        private var picture: Plain? = picture
        private lateinit var lumaNoise: BurstNoise
        private lateinit var blueNoise: BurstNoise
        private lateinit var redNoise: BurstNoise
        private val light = IntArray(width * height)
        // These hold numbers from 0 up, in as little memory as they fit in.
        private val blue = ShortArray(width / 2 * (height / 2))
        private val red = ShortArray(width / 2 * (height / 2))
        private val shares = ByteArray(width * height)
        private val colourShares = ByteArray(width / 2 * (height / 2))
        private var last = Warp()

        init {
            val lights = lights(1f)
            rows(height) { y ->
                for (i in y * width until (y + 1) * width) {
                    light[i] = lights[picture.luma[i].toInt() and 0xFF] * FULL
                    shares[i] = FULL.toByte()
                }
            }
            for (i in blue.indices) {
                blue[i] = ((picture.blue[i].toInt() and 0xFF) * FULL).toShort()
                red[i] = ((picture.red[i].toInt() and 0xFF) * FULL).toShort()
                colourShares[i] = FULL.toByte()
            }
        }

        private fun shareAt(i: Int) = shares[i].toInt() and 0xFF
        private fun colourShareAt(i: Int) = colourShares[i].toInt() and 0xFF

        fun merge(other: Plain): Boolean {
            // More or less light than the base got, if the camera changed its mind.
            val gain = exposure / other.exposure
            val tones = FloatArray(256) { 255 * LookMath.toEncoded((LookMath.toLinear(it / 255f) * gain).coerceAtMost(1f)) }
            val otherSteps = Steps.of(other.luma, width, height, tones)
            val warp = steps.lineUp(otherSteps, last) ?: return false
            picture?.let { measure(it, other, tones, otherSteps, warp) }
            val trust = trust(otherSteps, warp)
            if (trust.sumOf { it.toInt() } < trust.size * FULL * LEAST_SHARED) return false
            picture = null
            last = warp
            addLight(other.luma, lights(gain), warp, trust)
            addColour(other, warp, trust)
            merged++
            return true
        }

        private fun measure(own: Plain, other: Plain, tones: FloatArray, otherSteps: Steps, warp: Warp) {
            val plain = FloatArray(256) { it.toFloat() }
            lumaNoise = BurstNoise.of(own.luma, other.luma, tones, width, height, warp, own.luma, width, LIGHT_SIZES, steps.quarter to otherSteps.quarter)
            blueNoise = BurstNoise.of(own.blue, other.blue, plain, width / 2, height / 2, warp, own.luma, width, COLOUR.sizes)
            redNoise = BurstNoise.of(own.red, other.red, plain, width / 2, height / 2, warp, own.luma, width, COLOUR.sizes)
        }

        /** How far each 4 by 4 pixels of the other picture show the same as the base, from 0 to [FULL]. */
        private fun trust(other: Steps, warp: Warp): ByteArray {
            val own = steps.quarter
            val w = own.width
            val h = own.height
            val off = FloatArray(w * h)
            rows(h) { y ->
                for (x in 0 until w) {
                    val i = y * w + x
                    val seen = other.quarter.at(warp, x, y)
                    if (seen.isNaN()) {
                        off[i] = Float.NaN
                        continue
                    }
                    val tone = own.pixels[i]
                    val slopeX = own.pixels[if (x + 1 < w) i + 1 else i] - own.pixels[if (x > 0) i - 1 else i]
                    val slopeY = own.pixels[if (y + 1 < h) i + w else i] - own.pixels[if (y > 0) i - w else i]
                    val noise = lumaNoise.ofBlocks(tone)
                    // An edge half a pixel away is no movement.
                    val expected = 2 * noise * noise + 0.004f * (slopeX * slopeX + slopeY * slopeY)
                    off[i] = (seen - tone) * (seen - tone) / expected
                }
            }
            val trust = ByteArray(w * h)
            rows(h) { y ->
                for (x in 0 until w) {
                    if (off[y * w + x].isNaN()) continue
                    var sum = 0f
                    var count = 0
                    for (v in maxOf(y - 1, 0)..minOf(y + 1, h - 1)) for (u in maxOf(x - 1, 0)..minOf(x + 1, w - 1)) {
                        val value = off[v * w + u]
                        if (value.isNaN()) continue
                        sum += value
                        count++
                    }
                    trust[y * w + x] = (FULL * ((MOVED - sum / count) / (MOVED - STILL)).coerceIn(0f, 1f) + 0.5f).toInt().toByte()
                }
            }
            return trust
        }

        private fun addLight(from: ByteArray, lights: IntArray, warp: Warp, trust: ByteArray) {
            val trustWidth = steps.quarter.width
            rows(height) { y ->
                val line = warp.line(y, width, height)
                val trustRow = minOf(y / 4, steps.quarter.height - 1) * trustWidth
                for (x in 0 until width) {
                    val share = trust[trustRow + minOf(x / 4, trustWidth - 1)].toInt()
                    if (share == 0) continue
                    val fx = line.x(x)
                    val fy = line.y(x)
                    val left = fx shr 8
                    val top = fy shr 8
                    if (left < 1 || top < 1 || left >= width - 2 || top >= height - 2) continue
                    // A curve through 16 pixels. A plain mix of four would blur fine detail.
                    val a = (fx and 0xFF) * 4
                    val b = (fy and 0xFF) * 4
                    val a0 = CURVE[a]
                    val a1 = CURVE[a + 1]
                    val a2 = CURVE[a + 2]
                    val a3 = CURVE[a + 3]
                    var i = (top - 1) * width + left - 1
                    var sum = 0
                    for (v in 0 until 4) {
                        val across = lights[from[i].toInt() and 0xFF] * a0 + lights[from[i + 1].toInt() and 0xFF] * a1 +
                            lights[from[i + 2].toInt() and 0xFF] * a2 + lights[from[i + 3].toInt() and 0xFF] * a3
                        sum += (across shr 4) * CURVE[b + v]
                        i += width
                    }
                    val at = y * width + x
                    // Beside a bright edge this can be a little below black or above white, which the other pictures even out.
                    light[at] += ((sum + 2048) shr 12) * share
                    shares[at] = (shares[at] + share).toByte()
                }
            }
        }

        private fun addColour(from: Plain, warp: Warp, trust: ByteArray) {
            val w = width / 2
            val h = height / 2
            val trustWidth = steps.quarter.width
            rows(h) { y ->
                val line = warp.line(y, w, h)
                val trustRow = minOf(y / 2, steps.quarter.height - 1) * trustWidth
                for (x in 0 until w) {
                    val share = trust[trustRow + minOf(x / 2, trustWidth - 1)].toInt()
                    if (share == 0) continue
                    // Colour is shown much softer than light, so the nearest place will do.
                    val left = (line.x(x) + 128) shr 8
                    val top = (line.y(x) + 128) shr 8
                    if (left < 0 || top < 0 || left >= w || top >= h) continue
                    val i = top * w + left
                    val at = y * w + x
                    blue[at] = (blue[at] + (from.blue[i].toInt() and 0xFF) * share).toShort()
                    red[at] = (red[at] + (from.red[i].toInt() and 0xFF) * share).toShort()
                    colourShares[at] = (colourShares[at] + share).toByte()
                }
            }
        }

        /**
         * The light that black seems to have in red, green and blue, from 0 to 1: a black level that is slightly off, stray
         * light in the lens, and grain, which can only make black brighter. The darkest fiftieth of the picture shows it. If even that is much
         * brighter than a veil gets, the scene has no black, and nothing is taken away. [blocks] gets the light of each 8 by 8 pixels.
         */
        private fun veil(blocks: FloatArray): FloatArray {
            val w = width / 8
            val h = height / 8
            val seen = Array(3) { FloatArray(w * h) }
            rows(h) { y ->
                for (x in 0 until w) {
                    var sum = 0f
                    for (v in 0 until 8) for (u in 0 until 8) {
                        val i = (y * 8 + v) * width + x * 8 + u
                        sum += light[i] / shareAt(i).toFloat()
                    }
                    var cb = -128f
                    var cr = -128f
                    for (v in 0 until 4) for (u in 0 until 4) {
                        val i = (y * 4 + v) * (width / 2) + x * 4 + u
                        cb += (blue[i].toInt() and 0xFFFF) / (colourShareAt(i) * 16f)
                        cr += (red[i].toInt() and 0xFFFF) / (colourShareAt(i) * 16f)
                    }
                    blocks[y * w + x] = maxOf(sum, 0f) / 64 / WHITE
                    val l = 255 * LookMath.toEncoded(blocks[y * w + x])
                    seen[0][y * w + x] = l + 1.402f * cr
                    seen[1][y * w + x] = l - 0.344136f * cb - 0.714136f * cr
                    seen[2][y * w + x] = l + 1.772f * cb
                }
            }
            // All three from the same places: the lowest values of each colour alone would only be its strongest grain.
            val limit = blocks.copyOf().apply { sort() }[w * h / 50]
            val places = blocks.indices.filter { blocks[it] <= limit }
            return FloatArray(3) { colour ->
                val darkest = maxOf(places.map { seen[colour][it] }.average().toFloat(), 0f)
                LookMath.toLinear(darkest * (2 - darkest / VEIL).coerceIn(0f, 1f) / 255)
            }
        }

        /** The light of each tone without the [veil], in steps of a sixteenth, so that brightening a smooth wall leaves no bands. */
        private fun lit(veil: Float, gain: Float) =
            FloatArray(256 * 16) { maxOf(LookMath.toLinear(it / (255 * 16f)) - veil, 0f) / (1 - veil) * gain }

        /** The tone for light from 0 to [most]. The brightest part is squeezed in below white instead of being cut off. */
        private fun squeezed(most: Float) = IntArray(LIGHTS + 1) {
            val own = it * most / LIGHTS
            val room = (most - KNEE) / (1 - KNEE)
            val above = (own - KNEE) / (1 - KNEE)
            val light = if (most <= 1 || above <= 0) own else KNEE + (1 - KNEE) * above * (1 + above / (room * room)) / (1 + above)
            (255 * LookMath.toEncoded(light.coerceAtMost(1f)) + 0.5f).toInt()
        }

        fun finish(brightening: Float, contrast: BurstContrast, onRows: (Int, Int, IntArray) -> Unit) {
            val w = width / 2
            val h = height / 2
            val encoded = FloatArray(WHITE + 1) { 255 * LookMath.toEncoded(it / WHITE.toFloat()) }
            val luma = PixelValue { i ->
                val share = shareAt(i)
                val own = light[i].coerceIn(0, WHITE * share)
                val whole = own / share
                val part = (own - whole * share) / share.toFloat()
                encoded[whole] + part * (encoded[minOf(whole + 1, WHITE)] - encoded[whole])
            }
            val grains = FloatArray(256) { sqrt(FULL / maxOf(it, 1).toFloat()) }
            val grain = PixelValue { grains[shareAt(it)] }
            val colourGrain = PixelValue { grains[colourShareAt(it)] }
            // The brightness around each place decides how much grain to expect there.
            val colourTone = PixelValue { i -> luma.at(i / w * 2 * width + i % w * 2) }
            val blues = BurstCleaner(w, h, { (blue[it].toInt() and 0xFFFF) / colourShareAt(it).toFloat() - 128 }, colourTone, colourGrain, blueNoise, COLOUR).all()
            val reds = BurstCleaner(w, h, { (red[it].toInt() and 0xFFFF) / colourShareAt(it).toFloat() - 128 }, colourTone, colourGrain, redNoise, COLOUR).all()
            val lumas = BurstCleaner(width, height, luma, null, grain, lumaNoise, lightCleaning(contrast))
            val gain = 2f.pow(brightening)
            val blocks = FloatArray(width / 8 * (height / 8))
            val veil = veil(blocks)
            val (reddish, greenish, bluish) = veil.map { lit(it, gain) }
            val grey = Look.LUMA_R * veil[0] + Look.LUMA_G * veil[1] + Look.LUMA_B * veil[2]
            for (i in blocks.indices) blocks[i] = maxOf(blocks[i] - grey, 0f) / (1 - grey) * gain
            val map = ContrastMap(contrast, blocks, width / 8, height / 8, lit(grey, gain))
            val most = gain * map.most
            val squeezed = squeezed(most)
            fun tone(light: Float) = squeezed[minOf((light / most * LIGHTS + 0.5f).toInt(), LIGHTS)]
            fun place(value: Float) = (value * 16 + 0.5f).toInt().coerceIn(0, 255 * 16)
            val pixels = IntArray(width * STRIP)
            val clean = FloatArray(width * STRIP)
            val certain = FloatArray(width * STRIP)
            for (top in 0 until height step STRIP) {
                val rows = minOf(STRIP, height - top)
                lumas.strip(top, rows, clean, certain)
                rows(rows) { row ->
                    val cy = ((top + row) * 0.5f - 0.25f).coerceIn(0f, h - 1f)
                    val upper = cy.toInt()
                    val lower = minOf(upper + 1, h - 1)
                    val b = cy - upper
                    val around = FloatArray(width / 8)
                    map.row(top + row, around)
                    for (x in 0 until width) {
                        val cx = (x * 0.5f - 0.25f).coerceIn(0f, w - 1f)
                        val left = cx.toInt()
                        val right = minOf(left + 1, w - 1)
                        val a = cx - left
                        fun of(p: FloatArray) = (p[upper * w + left] * (1 - a) + p[upper * w + right] * a) * (1 - b) +
                            (p[lower * w + left] * (1 - a) + p[lower * w + right] * a) * b
                        val l = clean[row * width + x]
                        val cb = of(blues)
                        val cr = of(reds)
                        val factor = map.factor(place(certain[row * width + x]), x, around)
                        // JFIF, which is what Android's cameras use.
                        pixels[row * width + x] = (0xFF shl 24) or (tone(factor * reddish[place(l + 1.402f * cr)]) shl 16) or
                            (tone(factor * greenish[place(l - 0.344136f * cb - 0.714136f * cr)]) shl 8) or
                            tone(factor * bluish[place(l + 1.772f * cb)])
                    }
                }
                onRows(top, rows, pixels)
            }
        }
    }

    companion object {
        /** The sharpest of this many pictures is the one that the others are lined up with. */
        const val CHOICE = 3
        /** With fewer than this, an ordinary photo is better. */
        const val FEWEST = 3
        const val MOST = 15
        /** What one picture counts where nothing moved. [MOST] times this fits in a byte. */
        private const val FULL = 16
        /** Light is counted from 0 to this. */
        private const val WHITE = 16383
        /** A picture that shows less than this share of the base is no help. */
        private const val LEAST_SHARED = 0.3f
        /** How many times the expected difference still counts as the same thing, and how many as another. */
        private const val STILL = 2f
        private const val MOVED = 4f
        private const val STRIP = BurstCleaner.TILE
        /** The brightest tone that is taken for a veil as a whole. From twice this on, none of it is. */
        private const val VEIL = 14f
        /** Brightening changes light up to this evenly. */
        private const val KNEE = 0.5f
        private const val LIGHT_SIZES = 3
        /** Steps of light in the finished photo, fine enough that the darkest tones have no gaps. */
        private const val LIGHTS = 65536

        /** How much each of four pixels in a row counts for a place between the middle two, in 256ths, for 256 places. */
        private val CURVE = IntArray(256 * 4).also {
            for (place in 0 until 256) {
                val t = place / 256f
                val at = place * 4
                it[at] = (128 * t * (-1 + t * (2 - t))).roundToInt()
                it[at + 2] = (128 * t * (1 + t * (4 - 3 * t))).roundToInt()
                it[at + 3] = (128 * t * t * (t - 1)).roundToInt()
                it[at + 1] = 256 - it[at] - it[at + 2] - it[at + 3]
            }
        }

        private fun lights(gain: Float) =
            IntArray(256) { (WHITE * (LookMath.toLinear(it / 255f) * gain).coerceAtMost(1f) + 0.5f).toInt() }
    }
}

/** Runs [work] for every row, several at a time. */
internal fun rows(count: Int, work: (Int) -> Unit) = IntStream.range(0, count).parallel().forEach { work(it) }

/** A copy of a picture, tones from 0 to 255. */
private class Plain(frame: BurstFrame, private val width: Int, private val height: Int) {
    val exposure = frame.exposure
    val luma = ByteArray(width * height)
    val blue = ByteArray(width / 2 * (height / 2))
    val red = ByteArray(width / 2 * (height / 2))

    init {
        val y = frame.y.duplicate()
        rows(height) { row -> y.duplicate().apply { position(row * frame.yRowStride) }.get(luma, row * width, width) }
        val w = width / 2
        rows(height / 2) { row ->
            for (x in 0 until w) {
                val at = row * frame.uvRowStride + x * frame.uvPixelStride
                blue[row * w + x] = frame.u.get(at)
                red[row * w + x] = frame.v.get(at)
            }
        }
        if (frame.isLimited) {
            stretch(luma) { (it - 16) * 255 / 219 }
            stretch(blue) { 128 + (it - 128) * 255 / 224 }
            stretch(red) { 128 + (it - 128) * 255 / 224 }
        }
    }

    private fun stretch(plane: ByteArray, tone: (Int) -> Int) {
        val table = ByteArray(256) { tone(it).coerceIn(0, 255).toByte() }
        for (i in plane.indices) plane[i] = table[plane[i].toInt() and 0xFF]
    }

    /** Higher for the sharper one of two pictures of the same thing. Blocks of 8 pixels hide the grain. */
    fun sharpness(): Double {
        val w = width / 8
        val h = height / 8
        val small = FloatArray(w * h)
        rows(h) { y ->
            for (x in 0 until w) {
                var sum = 0
                for (v in 0 until 8) for (u in 0 until 8) sum += luma[(y * 8 + v) * width + x * 8 + u].toInt() and 0xFF
                small[y * w + x] = sum / 64f
            }
        }
        var sum = 0.0
        for (y in 0 until h - 1) for (x in 0 until w - 1) {
            val i = y * w + x
            val dx = small[i + 1] - small[i]
            val dy = small[i + w] - small[i]
            sum += dx * dx + dy * dy
        }
        return sum
    }
}
