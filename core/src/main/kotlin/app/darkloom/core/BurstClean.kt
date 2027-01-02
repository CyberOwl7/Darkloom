package app.darkloom.core

import java.util.concurrent.ConcurrentLinkedQueue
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
                val across = FloatArray(TILE * TILE)
                val tone = FloatArray(TILE * TILE)
                blur(light, TILE, TILE, 1, across, tone)
                blur(tone, TILE, TILE, 2, across, tone)
                val found = Array(2 * sizes) { Counts() }
                var owns = own
                var offs = off
                var nextOwn = FloatArray(TILE * TILE)
                var nextOff = FloatArray(TILE * TILE)
                for (level in 0 until sizes) {
                    blur(owns, TILE, TILE, 1 shl level, across, nextOwn)
                    blur(offs, TILE, TILE, 1 shl level, across, nextOff)
                    for (y in margin until TILE - margin) for (x in margin until TILE - margin) {
                        val i = y * TILE + x
                        found[level].add(tone[i], (offs[i] - nextOff[i]) * HALF)
                        found[level + sizes].add(tone[i], owns[i] - nextOwn[i])
                    }
                    owns = nextOwn.also { nextOwn = owns }
                    offs = nextOff.also { nextOff = offs }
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

internal fun lightCleaning(contrast: BurstContrast) = Cleaning(
    floatArrayOf(3f, 3f, 2.5f), floatArrayOf(0.35f, 0.3f, 0.3f), floatArrayOf(contrast.fine, contrast.medium, contrast.coarse),
)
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
    // The blurs reach 2, 4, 8 pixels and so on, one after another. Detail is judged with its neighbours, and that is softened.
    private val margin = 2 * ((1 shl cleaning.sizes) - 1) + 4
    private val sharpens = cleaning.sharpening.any { it > 0 }
    private val expected = Array(cleaning.sizes) { noise.table(it, sqrt(cleaning.strictness[it])) }
    private val grainOf = FloatArray(256) { noise.ofPixels(it.toFloat()) }
    private val unused = ConcurrentLinkedQueue<Scratch>()

    /** Used again for each tile, because Android takes longer to clean up after large arrays than to fill them. */
    private class Scratch(size: Int) {
        var current = FloatArray(size)
        var next = FloatArray(size)
        val across = FloatArray(size)
        val sums = FloatArray(size)
        val kept = FloatArray(size)
        val grains = FloatArray(size)
        val tones = IntArray(size)
        val clean = FloatArray(size)
        val certain = FloatArray(size)
        val low = FloatArray(size)
        val high = FloatArray(size)
    }

    fun all(): FloatArray {
        val out = FloatArray(width * height)
        val across = (width - 1) / TILE + 1
        val down = (height - 1) / TILE + 1
        rows(across * down) { tile(it % across * TILE, it / across * TILE, minOf(TILE, height - it / across * TILE), out, null, 0) }
        return out
    }

    /** Cleans [count] rows from [top] on into [out]. [certain] gets the same without sharpening and the grain that stays. */
    fun strip(top: Int, count: Int, out: FloatArray, certain: FloatArray) =
        rows((width - 1) / TILE + 1) { tile(it * TILE, top, count, out, certain, top) }

    /** Cleans a tile from [left] and [top] on into [out], which starts at the row [outTop]. Small tiles stay in the processor's cache. */
    private fun tile(left: Int, top: Int, count: Int, out: FloatArray, certain: FloatArray?, outTop: Int) {
        val fromX = maxOf(left - margin, 0)
        val fromY = maxOf(top - margin, 0)
        val right = minOf(left + TILE, width)
        val w = minOf(right + margin, width) - fromX
        val h = minOf(top + count + margin, height) - fromY
        val scratch = unused.poll() ?: Scratch((TILE + 2 * margin) * (TILE + 2 * margin))
        val grains = scratch.grains
        val tones = scratch.tones
        val clean = scratch.clean
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val at = (fromY + y) * width + fromX + x
            val own = value.at(at)
            scratch.current[i] = own
            tones[i] = (tone?.at(at) ?: own).toInt().coerceIn(0, 255)
            grains[i] = grain.at(at)
        }
        clean.fill(0f, 0, w * h)
        scratch.certain.fill(0f, 0, w * h)
        val rows = top - fromY until top - fromY + count
        val columns = left - fromX until right - fromX
        for (level in 0 until cleaning.sizes) {
            val detail = scratch.current
            val next = scratch.next
            blur(detail, w, h, 1 shl level, scratch.across, next)
            if (level == 0 && sharpens) range(next, w, h, scratch)
            for (i in 0 until w * h) detail[i] -= next[i]
            judge(detail, w, h, scratch, expected[level])
            val kept = scratch.kept
            val rest = cleaning.rest[level]
            val sharpening = cleaning.sharpening[level]
            for (y in rows) for (i in y * w + columns.first..y * w + columns.last) {
                val share = kept[i]
                clean[i] += detail[i] * (rest + (1 - rest) * share + sharpening * share * share)
                scratch.certain[i] += detail[i] * share
            }
            scratch.current = next
            scratch.next = detail
        }
        for (y in rows) for (x in columns) {
            val i = y * w + x
            var result = clean[i] + scratch.current[i]
            if (sharpens) {
                // Sharpening makes edges steeper. Without a limit it would also line them with dark and bright dots.
                val beyond = BEYOND * (scratch.high[i] - scratch.low[i]) + 2 * grainOf[tones[i]] * grains[i]
                val own = value.at((fromY + y) * width + fromX + x)
                result = result.coerceIn(minOf(scratch.low[i] - beyond, own), maxOf(scratch.high[i] + beyond, own))
            }
            val at = (fromY + y - outTop) * width + fromX + x
            out[at] = result
            if (certain != null) certain[at] = scratch.certain[i] + scratch.current[i]
        }
        unused += scratch
    }

    /**
     * How much of each pixel's detail is more than grain, from 0 to 1, into [Scratch.kept]. Judged with 24 neighbours and
     * softened, so that it does not flicker.
     */
    private fun judge(detail: FloatArray, w: Int, h: Int, scratch: Scratch, expected: FloatArray) {
        val squares = scratch.kept
        val sums = scratch.sums
        for (i in 0 until w * h) squares[i] = detail[i] * detail[i]
        for (y in 0 until h) {
            val row = y * w
            for (x in 2 until w - 2) {
                val i = row + x
                sums[i] = squares[i - 2] + squares[i - 1] + squares[i] + squares[i + 1] + squares[i + 2]
            }
            sums[row] = sums[row + 2]
            sums[row + 1] = sums[row + 2]
            sums[row + w - 1] = sums[row + w - 3]
            sums[row + w - 2] = sums[row + w - 3]
        }
        val share = scratch.kept
        val grains = scratch.grains
        val tones = scratch.tones
        for (y in 0 until h) {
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
        blur(share, w, h, 1, scratch.across, share)
    }

    /** The darkest and brightest of each pixel and its 24 neighbours, into [Scratch.low] and [Scratch.high]. */
    private fun range(from: FloatArray, w: Int, h: Int, scratch: Scratch) {
        val lows = scratch.sums
        val highs = scratch.across
        for (y in 0 until h) for (x in 0 until w) {
            var least = Float.MAX_VALUE
            var most = -Float.MAX_VALUE
            for (i in y * w + maxOf(x - 2, 0)..y * w + minOf(x + 2, w - 1)) {
                least = minOf(least, from[i])
                most = maxOf(most, from[i])
            }
            lows[y * w + x] = least
            highs[y * w + x] = most
        }
        for (y in 0 until h) {
            val first = maxOf(y - 2, 0)
            lows.copyInto(scratch.low, y * w, first * w, (first + 1) * w)
            highs.copyInto(scratch.high, y * w, first * w, (first + 1) * w)
            for (v in first + 1..minOf(y + 2, h - 1)) for (x in 0 until w) {
                scratch.low[y * w + x] = minOf(scratch.low[y * w + x], lows[v * w + x])
                scratch.high[y * w + x] = maxOf(scratch.high[y * w + x], highs[v * w + x])
            }
        }
    }

    companion object {
        /** Strips may have up to this many rows. */
        const val TILE = 256
        /** How far sharpening may go past the tones around a pixel, as a share of their range. */
        private const val BEYOND = 0.15f
    }
}

/** Softens with the weights 1 4 6 4 1, [apart] pixels from each other. [across] is for its own use; [out] may be [from]. */
private fun blur(from: FloatArray, w: Int, h: Int, apart: Int, across: FloatArray, out: FloatArray) {
    for (y in 0 until h) {
        val row = y * w
        fun edge(x: Int) {
            val a = from[row + maxOf(x - 2 * apart, 0)]
            val b = from[row + maxOf(x - apart, 0)]
            val d = from[row + minOf(x + apart, w - 1)]
            val e = from[row + minOf(x + 2 * apart, w - 1)]
            across[row + x] = (a + e + 4 * (b + d) + 6 * from[row + x]) / 16
        }
        val first = minOf(2 * apart, w)
        val last = maxOf(w - 2 * apart, first)
        for (x in 0 until first) edge(x)
        for (i in row + first until row + last) {
            across[i] = (from[i - 2 * apart] + from[i + 2 * apart] + 4 * (from[i - apart] + from[i + apart]) + 6 * from[i]) / 16
        }
        for (x in last until w) edge(x)
    }
    for (y in 0 until h) {
        val a = maxOf(y - 2 * apart, 0) * w
        val b = maxOf(y - apart, 0) * w
        val c = y * w
        val d = minOf(y + apart, h - 1) * w
        val e = minOf(y + 2 * apart, h - 1) * w
        for (x in 0 until w) {
            out[c + x] = (across[a + x] + across[e + x] + 4 * (across[b + x] + across[d + x]) + 6 * across[c + x]) / 16
        }
    }
}
