package app.darkloom.core

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.sqrt

/**
 * What changed between two pictures of nearly the same view. Places are compared only after lining the pictures up:
 * comparing the whole pictures would mistake a bright wall coming into view for a brighter lens.
 */
class LensStep private constructor(
    /** How much brighter red, green and blue became, in stops. 0 if that could be chance. */
    val stops: FloatArray,
    /** Where the view moved, as a share of the width and height. 0 where the picture has too little detail to tell. */
    val x: Float,
    val y: Float,
    /** How far from the middle things are now, as a multiple of before. Over 1 if the view got closer. */
    val scale: Float,
    /** How far apart the middle half of all places is, in stops. Another lens also draws fine detail differently. */
    private val spread: Float,
    /** How much of the change is left in the parts of the picture when [stops] are taken away. 0 is none, 1 is all. */
    private val left: Float,
) {
    /** A cut in light over the whole picture. Something moving through it changes only a part. */
    val isSudden: Boolean get() = isSudden(stops) && left < MOST_LEFT

    override fun toString() =
        "stops ${stops.joinToString { "%.3f".format(it) }}, moved %.4f %.4f, scale %.4f, spread %.3f, left %.2f"
            .format(x, y, scale, spread, left)

    companion object {
        /** A quick look at two rough pictures, which may be wrong. [between] is certain but slower. */
        internal fun mayHaveJumped(before: IntArray, now: IntArray): Boolean {
            val stops = FloatArray(3)
            for (i in 0..2) {
                val changes = Changes(before.size / 2)
                for (place in before.indices step 2) changes.add(before[place], now[place], 16 - 8 * i)
                stops[i] = changes.middle() ?: return false
            }
            return isSudden(stops)
        }

        /** Compares two pictures of [LensMatch.WIDTH] by [LensMatch.HEIGHT]. Null if they show too different things. */
        fun between(before: IntArray, now: IntArray): LensStep? {
            val view = lineUp(before, now)
            val width = LensMatch.WIDTH
            val height = LensMatch.HEIGHT
            val columns = view.columns(width)
            val rows = view.rows(height)
            var spread = 0f
            var changed = 0f
            var left = 0f
            var isCertain = false
            val stops = FloatArray(3) { colour ->
                val changes = Changes(before.size / 4)
                val parts = Array(PARTS * PARTS) { Changes(before.size / 4 / (PARTS * PARTS)) }
                for (y in 0 until height) for (x in y * 3 % 4 until width step 4) {
                    if (rows[y] < 0 || columns[x] < 0) continue
                    val old = before[y * width + x]
                    val new = now[rows[y] * width + columns[x]]
                    changes.add(old, new, 16 - 8 * colour)
                    parts[y * PARTS / height * PARTS + x * PARTS / width].add(old, new, 16 - 8 * colour)
                }
                val middle = changes.middle() ?: return null
                spread = maxOf(spread, changes.spread())
                val steps = parts.mapNotNull { it.middle() }.sorted()
                for (step in steps) {
                    changed += abs(step)
                    left += abs(step - middle)
                }
                if (steps.size >= PARTS) {
                    val typical = steps[steps.size / 2]
                    // 1.85 turns the middle deviation into how far off the middle of many parts may be.
                    val chance = 1.85f * steps.map { abs(it - typical) }.sorted()[steps.size / 2] / sqrt(steps.size.toFloat())
                    if (abs(middle) > 2 * chance) isCertain = true
                }
                middle
            }
            if (spread > MOST_SPREAD) return null
            val share = if (changed > 0f) left / changed else 1f
            val certain = if (isCertain) stops else FloatArray(3)
            return LensStep(certain, view.dx / width, view.dy / height, view.scale, spread, share)
        }

        private fun isSudden(stops: FloatArray): Boolean {
            val brightness = stops.average().toFloat()
            return abs(brightness) > 0.05f || stops.any { abs(it - brightness) > 0.03f }
        }

        /**
         * Android runs new code slowly until it has run many times, and a change of lens leaves no time for that.
         * So run it beforehand, on a thread of its own.
         */
        fun warmUp() {
            if (isWarm.getAndSet(true)) return
            val end = System.nanoTime() + 3_000_000_000L
            val pictures = List(2) { shift ->
                IntArray(LensMatch.WIDTH * LensMatch.HEIGHT) { place ->
                    val x = (place % LensMatch.WIDTH + shift) / 9
                    val y = place / LensMatch.WIDTH / 7
                    (60 + (x * 37 + y * 53) % 120) * 0x10101
                }
            }
            var runs = 0
            while (runs++ < 60 && System.nanoTime() < end) {
                between(pictures[0], pictures[1])
                mayHaveJumped(pictures[0], pictures[1])
            }
        }

        private val isWarm = AtomicBoolean()

        /** Where the same things are in two pictures, by trying places on small copies first. */
        private fun lineUp(before: IntArray, now: IntArray): View {
            val old = Tones.of(before)
            val new = Tones.of(now)
            val oldHalf = old.half()
            val newHalf = new.half()

            val oldQuarter = oldHalf.half()
            val newQuarter = newHalf.half()
            val oldEighth = oldQuarter.half()
            val newEighth = newQuarter.half()
            // Close things move far between two lenses, so look far, but on a tiny picture.
            val roughs = SCALES.map { scale ->
                val far = Search(oldEighth, newEighth, every = 1).apply { around(View(scale, 0f, 0f), FAR) }
                Search(oldQuarter, newQuarter, every = 2).apply {
                    around(View(scale, 0f, 0f), NEAR)
                    around(far.best.twice(), 1)
                }
            }
            // A plain wall, or a scene with much movement, fits everywhere about as well.
            if (roughs.minOf { it.least } > MOST_LIKE_ELSEWHERE * roughs.map { it.average }.average()) return View(1f, 0f, 0f)

            // So small, the pictures do not show the scale well. So look at the best places once more.
            val half = Search(oldHalf, newHalf, every = 4)
            for (rough in roughs.sortedBy { it.least }.take(3)) half.around(rough.best.twice(), 1)
            val around = half.best
            for (more in ZOOMS) half.around(View(around.scale + more, around.dx, around.dy), 1)
            val near = Search(old, new, every = 8)
            val closer = half.best.twice()
            for (more in ZOOMS) near.around(View(closer.scale + more / 2, closer.dx, closer.dy), 1)
            val best = near.best
            val low = near.least

            /** The lowest point between the pixels, from the best one and its neighbours. */
            fun between(left: View, right: View): Float {
                val a = near.difference(left)
                val b = near.difference(right)
                val curve = a + b - 2 * low
                return if (curve <= 0f) 0f else ((a - b) / (2 * curve)).coerceIn(-0.5f, 0.5f)
            }
            return View(
                best.scale + 0.0075f * between(best.scaled(-0.0075f), best.scaled(0.0075f)),
                best.dx + between(best.moved(-1, 0), best.moved(1, 0)),
                best.dy + between(best.moved(0, -1), best.moved(0, 1)),
            )
        }

        /** How much the zoom may move from one picture to the next. */
        private val SCALES = floatArrayOf(1f, 0.97f, 1.03f, 0.94f, 1.06f)
        private val ZOOMS = floatArrayOf(0f, -0.015f, 0.015f)
        /** How far the view is searched, in 1/16 of the width on a tiny picture and in 1/32 on a larger one. */
        private const val FAR = 4
        private const val NEAR = 2
        // From recordings with a real phone: lined up well, two lenses gave a spread of 0.9 and a fit of 0.7.
        private const val MOST_SPREAD = 1.2f
        private const val MOST_LIKE_ELSEWHERE = 0.8f
        /** The picture is divided into this many parts each way, to see whether all changed alike. */
        private const val PARTS = 4
        private const val MOST_LEFT = 0.6f
    }

    /** A place in the old picture is found in the new one by scaling around the middle and then moving. In pixels. */
    private class View(val scale: Float, val dx: Float, val dy: Float) {
        fun columns(width: Int) = places(width, dx)
        fun rows(height: Int) = places(height, dy)

        /** For each place along one side: where it is in the new picture, or -1 if outside. */
        private fun places(size: Int, move: Float) = IntArray(size) {
            val from = (it + 0.5f - size / 2f) * scale + size / 2f + move
            if (from < 0 || from >= size) -1 else from.toInt()
        }

        fun twice() = View(scale, dx * 2, dy * 2)
        fun scaled(more: Float) = View(scale + more, dx, dy)
        fun moved(x: Int, y: Int) = View(scale, dx + x, dy + y)
    }

    /** Looks for the view that fits best, at one in [every] places of each row. */
    private class Search(private val before: Tones, private val now: Tones, private val every: Int) {
        private val differences = FloatArray(before.stops.size)
        private var sum = 0f
        private var tried = 0
        var best = View(1f, 0f, 0f)
            private set
        var least = Float.MAX_VALUE
            private set
        val average get() = sum / tried

        fun around(view: View, reach: Int) {
            for (dy in -reach..reach) for (dx in -reach..reach) {
                val moved = view.moved(dx, dy)
                val difference = difference(moved)
                sum += difference
                tried++
                if (difference < least) {
                    least = difference
                    best = moved
                }
            }
        }

        /** How badly the two fit, in stops, whatever the difference in brightness. Called often, so it is kept plain. */
        fun difference(view: View): Float {
            val width = before.width
            val columns = view.columns(width)
            val rows = view.rows(before.height)
            val old = before.stops
            val new = now.stops
            var count = 0
            var sum = 0f
            for (y in rows.indices) {
                if (rows[y] < 0) continue
                val oldRow = y * width
                val newRow = rows[y] * width
                var x = y * (every / 2 + 1) % every
                while (x < width) {
                    val column = columns[x]
                    if (column >= 0) {
                        val difference = new[newRow + column] - old[oldRow + x]
                        differences[count++] = difference
                        sum += difference
                    }
                    x += every
                }
            }
            if (count == 0) return Float.MAX_VALUE
            val middle = sum / count
            var left = 0f
            for (i in 0 until count) {
                val off = differences[i] - middle
                left += if (off > 1f || off < -1f) 1f else if (off < 0f) -off else off
            }
            return left / count
        }
    }

    /** The green of a picture, which carries most of the detail, in stops. */
    private class Tones(val stops: FloatArray, val width: Int, val height: Int) {
        fun half() = Tones(
            FloatArray(stops.size / 4) {
                val corner = it / (width / 2) * 2 * width + it % (width / 2) * 2
                (stops[corner] + stops[corner + 1] + stops[corner + width] + stops[corner + width + 1]) / 4
            },
            width / 2, height / 2,
        )

        companion object {
            fun of(pixels: IntArray) =
                Tones(FloatArray(pixels.size) { STOPS[(pixels[it] shr 8) and 0xFF] }, LensMatch.WIDTH, LensMatch.HEIGHT)
        }
    }

    /** How much one colour changed at many places. */
    private class Changes(private val places: Int) {
        private val stops = FloatArray(places)
        private var count = 0

        fun add(before: Int, now: Int, shift: Int) {
            val from = (before shr shift) and 0xFF
            val to = (now shr shift) and 0xFF
            // Too dark to tell, or too bright to have kept its colour.
            if (from in 8..244 && to in 8..244) stops[count++] = STOPS[to] - STOPS[from]
        }

        fun middle(): Float? {
            if (count < places / 8) return null
            stops.sort(0, count)
            return stops[count / 2]
        }

        /** Call [middle] first. */
        fun spread() = stops[count * 3 / 4] - stops[count / 4]
    }
}

/** The light behind each sRGB level, in stops. */
private val STOPS = FloatArray(256) { log2(LookMath.toLinear(maxOf(it, 4) / 255f)) }
