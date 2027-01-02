package app.darkloom.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * How strong the grain of one picture is, for each brightness, measured from what differs between two pictures of the same
 * thing. Neighbouring pixels of one picture would not show it, because phones smear the grain over several.
 */
internal class BurstNoise private constructor(
    /** In each size of detail, from fine to coarse, split as [BurstCleaner] does. */
    private val details: Array<FloatArray>,
    /** In the average of 4 by 4 pixels. */
    private val blocks: FloatArray?,
) {
    fun ofBlocks(tone: Float) = at(checkNotNull(blocks), tone)

    /** In single pixels. */
    fun ofPixels(tone: Float) = sqrt(details.sumOf { val own = at(it, tone).toDouble(); own * own }).toFloat()

    /** For every whole tone, to look up instead of working it out for each pixel. */
    fun table(level: Int, factor: Float) = FloatArray(256) { at(details[level], it.toFloat()) * factor }

    private fun at(own: FloatArray, tone: Float): Float {
        val place = (step(tone) - 0.5f).coerceIn(0f, TONES - 1.001f)
        val i = place.toInt()
        return own[i] + (place - i) * (own[i + 1] - own[i])
    }

    /** Counts how often each size of difference occurs, for each brightness. */
    private class Counts {
        private val counts = Array(TONES) { IntArray(OFFS) }

        fun add(tone: Float, off: Float) {
            counts[step(tone).toInt().coerceIn(0, TONES - 1)][minOf((abs(off) * FINENESS).toInt(), OFFS - 1)]++
        }

        fun add(other: Counts) {
            for (t in 0 until TONES) for (i in 0 until OFFS) counts[t][i] += other.counts[t][i]
        }

        /** The strength of the grain. Most of a picture is plain and still, so a middling difference is grain alone. */
        fun strengths(): FloatArray {
            val found = FloatArray(TONES) { tone ->
                val own = counts[tone]
                val count = own.sum()
                if (count < 200) return@FloatArray Float.NaN
                var seen = 0
                val middle = own.indices.first { seen += own[it]; seen >= count * SHARE }
                (middle + 0.5f) / FINENESS / SHARE_REACHES
            }
            // A brightness that hardly occurs takes over from the nearest one that does.
            return FloatArray(TONES) { tone ->
                found.indices.filter { !found[it].isNaN() }.minByOrNull { abs(it - tone) }?.let { found[it] } ?: 1f
            }
        }
    }

    companion object {
        private const val TONES = 24
        private const val OFFS = 2048
        private const val FINENESS = 32
        /** This share of all grain is below [SHARE_REACHES] times its strength. */
        private const val SHARE = 0.65f
        private const val SHARE_REACHES = 0.935f
        private const val TILE = 128
        private const val LEAST = 0.02f
        private val HALF = sqrt(0.5f)

        /** Narrow for dark tones, where the grain changes quickly. */
        private fun step(tone: Float) = sqrt(maxOf(tone, 0f) / 256) * TONES

        /**
         * Compares [base] with [other], whose tones [tones] makes comparable, where [warp] puts it. [luma] has the
         * brightness of the base and may be larger. [sizes] says how many sizes of detail to measure. With [quarters], of
         * both pictures, it measures blocks as well.
         */
        fun of(
            base: ByteArray, other: ByteArray, tones: FloatArray, width: Int, height: Int, warp: Warp,
            luma: ByteArray, lumaWidth: Int, sizes: Int, quarters: Pair<Step, Step>? = null,
        ): BurstNoise {
            val scale = lumaWidth / width
            // As far as the blurs reach.
            val margin = 2 * ((1 shl sizes) - 1)
            // A hundred small pieces, spread over the picture, are enough.
            val apart = maxOf(TILE, sqrt(width * height / 100f).toInt())
            val across = (width - TILE) / apart + 1
            val down = (height - TILE) / apart + 1
            val pieces = arrayOfNulls<Array<Counts>>(across * down)
            rows(pieces.size) { piece ->
                val left = piece % across * apart
                val top = piece / across * apart
                val own = FloatArray(TILE * TILE)
                val off = FloatArray(TILE * TILE)
                val light = FloatArray(TILE * TILE)
                for (y in 0 until TILE) {
                    val line = warp.line(top + y, width, height)
                    for (x in 0 until TILE) {
                        // The nearest pixel, because a mix of four has less grain.
                        val u = (line.x(left + x) + 128) shr 8
                        val v = (line.y(left + x) + 128) shr 8
                        if (u !in 0 until width || v !in 0 until height) return@rows
                        val at = y * TILE + x
                        own[at] = (base[(top + y) * width + left + x].toInt() and 0xFF).toFloat()
                        off[at] = own[at] - tones[other[v * width + u].toInt() and 0xFF]
                        light[at] = (luma[(top + y) * scale * lumaWidth + (left + x) * scale].toInt() and 0xFF).toFloat()
                    }
                }
                val tone = blur(blur(light, TILE, TILE, 1), TILE, TILE, 2)
                val found = Array(2 * sizes) { Counts() }
                var owns = own
                var offs = off
                for (level in 0 until sizes) {
                    val nextOwn = blur(owns, TILE, TILE, 1 shl level)
                    val nextOff = blur(offs, TILE, TILE, 1 shl level)
                    for (y in margin until TILE - margin) for (x in margin until TILE - margin) {
                        val i = y * TILE + x
                        found[level].add(tone[i], (offs[i] - nextOff[i]) * HALF)
                        found[level + sizes].add(tone[i], owns[i] - nextOwn[i])
                    }
                    owns = nextOwn
                    offs = nextOff
                }
                pieces[piece] = found
            }
            val all = Array(2 * sizes) { Counts() }
            for (piece in pieces) piece?.forEachIndexed { i, counts -> all[i].add(counts) }
            return BurstNoise(
                // One picture's detail holds all of its grain, so anything above that is something that moved.
                Array(sizes) { level -> least(all[level].strengths(), all[level + sizes].strengths(), 1f) },
                quarters?.let { (own, seen) -> blocks(own, seen, warp) },
            )
        }

        private fun blocks(base: Step, other: Step, warp: Warp): FloatArray {
            val w = base.width
            val h = base.height
            val off = FloatArray(w * h)
            rows(h) { y ->
                val line = warp.line(y, w, h)
                for (x in 0 until w) {
                    val u = (line.x(x) + 128) shr 8
                    val v = (line.y(x) + 128) shr 8
                    off[y * w + x] = if (u in 0 until w && v in 0 until h) base.pixels[y * w + x] - other.pixels[v * w + u] else Float.NaN
                }
            }
            val plain = Counts()
            val checked = Counts()
            for (y in 0 until h - 1 step 2) for (x in 0 until w - 1 step 2) {
                val i = y * w + x
                val check = (off[i] - off[i + 1] - off[i + w] + off[i + w + 1]) / 2
                if (check.isNaN()) continue
                val tone = (base.pixels[i] + base.pixels[i + 1] + base.pixels[i + w] + base.pixels[i + w + 1]) / 4
                plain.add(tone, off[i] * HALF)
                checked.add(tone, check * HALF)
            }
            // Something that moved differs as a whole, but hardly in a checked pattern. Coarse grain does a little.
            return least(plain.strengths(), checked.strengths(), 2f)
        }

        private fun least(own: FloatArray, most: FloatArray, factor: Float) =
            FloatArray(TONES) { maxOf(minOf(own[it], most[it] * factor), LEAST) }
    }
}

/** An ordinary function type would make an object of every single number, which takes seconds for a photo. */
internal fun interface PixelValue {
    fun at(i: Int): Float
}

/** What [BurstCleaner] does to each size of detail, from fine to coarse. */
internal class Cleaning(
    /** How far above the grain detail has to stand out to stay. */
    val strictness: FloatArray,
    /** How much of the grain stays, so that plain areas do not look like plastic. */
    val rest: FloatArray,
    /** How much stronger the detail gets that stays. */
    val sharpening: FloatArray,
) {
    val sizes get() = strictness.size
}

internal val LIGHT = Cleaning(floatArrayOf(3f, 3f, 2.5f), floatArrayOf(0.35f, 0.3f, 0.3f), floatArrayOf(2f, 1.2f, 0.2f))
/** One size more, because coarse blotches of colour are seen most. */
internal val COLOUR = Cleaning(floatArrayOf(4f, 4f, 4f, 4f), floatArrayOf(0f, 0f, 0f, 0.1f), floatArrayOf(0f, 0f, 0f, 0f))

/**
 * Takes the remaining grain out of one plane of a picture and sharpens what is left. It splits the picture into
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
        // The blurs reach 2, 4, 8 pixels and so on, one after another. Detail is judged with its neighbours, and that is softened.
        val margin = 2 * ((1 shl cleaning.sizes) - 1) + 4
        val from = maxOf(top - margin, 0)
        val h = minOf(top + count + margin, height) - from
        val w = width
        var current = FloatArray(w * h)
        val grains = FloatArray(w * h)
        val tones = IntArray(w * h)
        rows(h) { y ->
            for (i in y * w until (y + 1) * w) {
                val own = value.at(from * w + i)
                current[i] = own
                tones[i] = (tone?.at(from * w + i) ?: own).toInt().coerceIn(0, 255)
                grains[i] = grain.at(from * w + i)
            }
        }
        rows(count) { y -> out.fill(0f, y * w, (y + 1) * w) }
        val skip = top - from
        val sharpens = cleaning.sharpening.any { it > 0 }
        val lowest = if (sharpens) FloatArray(w * count) else null
        val highest = if (sharpens) FloatArray(w * count) else null
        for (level in 0 until cleaning.sizes) {
            val next = blur(current, w, h, 1 shl level)
            if (level == 0 && lowest != null && highest != null) range(next, w, h, skip, count, lowest, highest)
            val detail = current
            rows(h) { y -> for (i in y * w until (y + 1) * w) detail[i] -= next[i] }
            val kept = kept(detail, w, h, tones, grains, noise.table(level, sqrt(cleaning.strictness[level])))
            val rest = cleaning.rest[level]
            val sharpening = cleaning.sharpening[level]
            rows(count) { row ->
                val here = (row + skip) * w
                for (x in 0 until w) {
                    val i = row * w + x
                    val share = kept[here + x]
                    out[i] += detail[here + x] * (rest + (1 - rest) * share + sharpening * share * share)
                }
            }
            current = next
        }
        val grainOf = FloatArray(256) { noise.ofPixels(it.toFloat()) }
        rows(count) { y ->
            for (x in 0 until w) {
                val i = y * w + x
                out[i] += current[(y + skip) * w + x]
                if (lowest == null || highest == null) continue
                // Sharpening makes edges steeper. Without a limit it would also line them with dark and bright dots.
                val beyond = BEYOND * (highest[i] - lowest[i]) + 2 * grainOf[tones[skip * w + i]] * grains[skip * w + i]
                val own = value.at(top * w + i)
                out[i] = out[i].coerceIn(minOf(lowest[i] - beyond, own), maxOf(highest[i] + beyond, own))
            }
        }
    }

    /** How much of each pixel's detail is more than grain, from 0 to 1. Judged with 24 neighbours and softened, so that it does not flicker. */
    private fun kept(detail: FloatArray, w: Int, h: Int, tones: IntArray, grains: FloatArray, expected: FloatArray): FloatArray {
        val sums = FloatArray(w * h)
        rows(h) { y ->
            val row = y * w
            fun at(x: Int) = square(detail[row + x.coerceIn(0, w - 1)])
            var sum = at(-2) + at(-1) + at(0) + at(1) + at(2)
            for (x in 0 until w) {
                // The running sum may end up slightly below 0.
                sums[row + x] = maxOf(sum, 0f)
                sum += at(x + 3) - at(x - 2)
            }
        }
        val share = FloatArray(w * h)
        rows(h) { y ->
            val a = maxOf(y - 2, 0) * w
            val b = maxOf(y - 1, 0) * w
            val c = y * w
            val d = minOf(y + 1, h - 1) * w
            val e = minOf(y + 2, h - 1) * w
            for (x in 0 until w) {
                val around = (sums[a + x] + sums[b + x] + sums[c + x] + sums[d + x] + sums[e + x]) / 25
                val grain = expected[tones[c + x]] * grains[c + x]
                share[c + x] = maxOf(1 - grain * grain / maxOf(around, 1e-6f), 0f)
            }
        }
        return blur(share, w, h, 1)
    }

    /** The darkest and brightest of each pixel and its 24 neighbours. */
    private fun range(from: FloatArray, w: Int, h: Int, skip: Int, count: Int, lowest: FloatArray, highest: FloatArray) {
        val low = FloatArray(w * h)
        val high = FloatArray(w * h)
        rows(h) { y ->
            val row = y * w
            for (x in 0 until w) {
                var least = from[row + x]
                var most = least
                for (u in maxOf(x - 2, 0)..minOf(x + 2, w - 1)) {
                    least = minOf(least, from[row + u])
                    most = maxOf(most, from[row + u])
                }
                low[row + x] = least
                high[row + x] = most
            }
        }
        rows(count) { row ->
            val to = row * w
            val y = row + skip
            low.copyInto(lowest, to, y * w, (y + 1) * w)
            high.copyInto(highest, to, y * w, (y + 1) * w)
            for (v in maxOf(y - 2, 0)..minOf(y + 2, h - 1)) for (x in 0 until w) {
                lowest[to + x] = minOf(lowest[to + x], low[v * w + x])
                highest[to + x] = maxOf(highest[to + x], high[v * w + x])
            }
        }
    }

    private fun square(v: Float) = v * v

    private companion object {
        const val STRIP = 256
        /** How far sharpening may go past the tones around a pixel, as a share of their range. */
        const val BEYOND = 0.15f
    }
}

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
