package app.darkloom.core

import kotlin.math.abs
import kotlin.math.sqrt

/** How strong a picture's grain is, for fine, medium and coarse grain, and for each brightness. */
internal class BurstNoise private constructor(private val levels: Array<FloatArray>) {
    fun at(level: Int, tone: Float): Float {
        val place = (tone / 256 * TONES - 0.5f).coerceIn(0f, TONES - 1.001f)
        val i = place.toInt()
        val own = levels[level]
        return own[i] + (place - i) * (own[i + 1] - own[i])
    }

    /** The same for every whole tone, to look up instead of working it out for each pixel. */
    fun table(level: Int, factor: Float) = FloatArray(256) { at(level, it.toFloat()) * factor }

    companion object {
        private const val TONES = 16
        private const val OFFS = 1024

        /**
         * Compares each pixel with its neighbours in a checked pattern, which flat areas and straight edges leave at 0.
         * The usual result is the grain, as most of a picture is plain. [luma] may be larger than [plane].
         */
        fun of(plane: ByteArray, width: Int, height: Int, luma: ByteArray, lumaWidth: Int): BurstNoise {
            val scale = lumaWidth / width
            var w = width
            var h = height
            var own = FloatArray(0)
            var tones = FloatArray(0)
            return BurstNoise(
                Array(3) { level ->
                    if (level == 0) {
                        own = FloatArray(w * h) { (plane[it].toInt() and 0xFF).toFloat() }
                        tones = FloatArray(w * h) { (luma[it / w * scale * lumaWidth + it % w * scale].toInt() and 0xFF).toFloat() }
                    } else {
                        own = Step(w, h, own).half().pixels
                        tones = Step(w, h, tones).half().pixels
                        w /= 2
                        h /= 2
                    }
                    measure(own, tones, w, h)
                },
            )
        }

        private fun measure(own: FloatArray, tones: FloatArray, w: Int, h: Int): FloatArray {
            val counts = Array(TONES) { IntArray(OFFS) }
            val every = if (w > 1500) 4 else 2
            for (y in 0 until h - 1 step every) for (x in 0 until w - 1 step every) {
                val i = y * w + x
                val off = abs(own[i] - own[i + 1] - own[i + w] + own[i + w + 1]) / 2
                val tone = (tones[i] + tones[i + 1] + tones[i + w] + tones[i + w + 1]) / 4
                counts[(tone / 256 * TONES).toInt().coerceIn(0, TONES - 1)][minOf((off * 16).toInt(), OFFS - 1)]++
            }
            val found = FloatArray(TONES) { tone ->
                val own = counts[tone]
                val count = own.sum()
                if (count < 200) return@FloatArray Float.NaN
                var seen = 0
                val middle = own.indices.first { seen += own[it]; seen >= count / 2 }
                maxOf(1.48f * (middle + 0.5f) / 16, 0.25f)
            }
            // A brightness that hardly occurs takes over from the nearest one that does.
            return FloatArray(TONES) { tone ->
                found.indices.filter { !found[it].isNaN() }.minByOrNull { abs(it - tone) }?.let { found[it] } ?: 1f
            }
        }
    }
}

/** An ordinary function type would make an object of every single number, which takes seconds for a photo. */
internal fun interface PixelValue {
    fun at(i: Int): Float
}

/** What [BurstCleaner] does to fine, medium and coarse detail. */
internal class Cleaning(
    /** How far above the grain detail has to stand out to stay. */
    val strictness: FloatArray,
    /** How much of the grain stays, so that plain areas do not look like plastic. */
    val rest: FloatArray,
    /** How much stronger the detail gets that stays. */
    val sharpening: FloatArray,
)

internal val LIGHT = Cleaning(floatArrayOf(2.2f, 2f, 1.6f), floatArrayOf(0.2f, 0.25f, 0.4f), floatArrayOf(1.2f, 0.7f, 0.1f))
internal val COLOUR = Cleaning(floatArrayOf(4f, 4f, 4f), floatArrayOf(0f, 0f, 0.1f), floatArrayOf(0f, 0f, 0f))

/**
 * Takes the remaining grain out of one plane of a picture and sharpens what is left. It splits the picture into three
 * sizes of detail, and keeps detail where it stands out from the grain that [noise] says to expect. [value], [tone] and
 * [grain] are asked for each pixel: its value, its brightness (null if that is the value), and the share of the grain
 * left after merging.
 */
internal class BurstCleaner(
    private val width: Int,
    private val height: Int,
    private val value: PixelValue,
    private val tone: PixelValue?,
    private val grain: PixelValue,
    private val noise: BurstNoise,
    private val cleaning: Cleaning,
) {
    fun all(): FloatArray {
        val out = FloatArray(width * height)
        val strip = FloatArray(width * STRIP)
        for (top in 0 until height step STRIP) {
            val rows = minOf(STRIP, height - top)
            strip(top, rows, strip)
            strip.copyInto(out, top * width, 0, rows * width)
        }
        return out
    }

    /** Cleans [count] rows from [top] on into [out]. */
    fun strip(top: Int, count: Int, out: FloatArray) {
        val from = maxOf(top - MARGIN, 0)
        val h = minOf(top + count + MARGIN, height) - from
        val w = width
        var current = FloatArray(w * h)
        val grains = FloatArray(w * count)
        val tones = IntArray(w * count)
        rows(h) { y -> for (x in 0 until w) current[y * w + x] = value.at((from + y) * w + x) }
        rows(count) { y -> out.fill(0f, y * w, (y + 1) * w) }
        val skip = top - from
        val values = current
        rows(count) { y ->
            for (x in 0 until w) {
                val i = y * w + x
                val own = tone?.at(top * w + i) ?: values[skip * w + i]
                tones[i] = own.toInt().coerceIn(0, 255)
                grains[i] = grain.at(top * w + i)
            }
        }
        for (level in 0 until 3) {
            val next = blur(current, w, h, 1 shl level)
            val detail = current
            rows(h) { y -> for (i in y * w until (y + 1) * w) detail[i] -= next[i] }
            // Times three, because nine squares are added up below.
            val expected = noise.table(level, PART[level] * 3 * sqrt(cleaning.strictness[level]))
            val rest = cleaning.rest[level]
            val sharpening = cleaning.sharpening[level]
            rows(count) { row ->
                val y = row + skip
                val above = maxOf(y - 1, 0) * w
                val here = y * w
                val below = minOf(y + 1, h - 1) * w
                for (x in 0 until w) {
                    val left = if (x > 0) x - 1 else x
                    val right = if (x < w - 1) x + 1 else x
                    val around = square(detail[above + left]) + square(detail[above + x]) + square(detail[above + right]) +
                        square(detail[here + left]) + square(detail[here + x]) + square(detail[here + right]) +
                        square(detail[below + left]) + square(detail[below + x]) + square(detail[below + right])
                    val noise = expected[tones[row * w + x]] * grains[row * w + x]
                    val kept = maxOf(1 - noise * noise / maxOf(around, 1e-6f), 0f)
                    out[row * w + x] += detail[here + x] * (rest + (1 - rest) * kept + sharpening * kept)
                }
            }
            current = next
        }
        rows(count) { y -> for (x in 0 until w) out[y * w + x] += current[(y + skip) * w + x] }
    }

    private fun square(v: Float) = v * v

    /** Softens with the weights 1 4 6 4 1, [apart] pixels from each other. */
    private fun blur(from: FloatArray, w: Int, h: Int, apart: Int): FloatArray {
        val across = FloatArray(w * h)
        rows(h) { y ->
            val row = y * w
            for (x in 0 until w) {
                val a = from[row + maxOf(x - 2 * apart, 0)]
                val b = from[row + maxOf(x - apart, 0)]
                val d = from[row + minOf(x + apart, w - 1)]
                val e = from[row + minOf(x + 2 * apart, w - 1)]
                across[row + x] = (a + e + 4 * (b + d) + 6 * from[row + x]) / 16
            }
        }
        val out = FloatArray(w * h)
        rows(h) { y ->
            val a = maxOf(y - 2 * apart, 0) * w
            val b = maxOf(y - apart, 0) * w
            val c = y * w
            val d = minOf(y + apart, h - 1) * w
            val e = minOf(y + 2 * apart, h - 1) * w
            for (x in 0 until w) {
                out[c + x] = (across[a + x] + across[e + x] + 4 * (across[b + x] + across[d + x]) + 6 * across[c + x]) / 16
            }
        }
        return out
    }

    private companion object {
        const val STRIP = 64
        /** Blurs reach 2, 4 and 8 pixels, one after another, and detail is judged with its neighbours. */
        const val MARGIN = 15
        /** The share of the measured grain that ends up in each size of detail. */
        val PART = floatArrayOf(0.89f, 0.4f, 0.34f)
    }
}
