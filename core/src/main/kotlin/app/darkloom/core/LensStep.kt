package app.darkloom.core

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.log2

/**
 * What changed between two pictures of nearly the same view. Places are compared only after lining the pictures up:
 * comparing the whole pictures would mistake a bright wall coming into view for a brighter lens.
 */
class LensStep private constructor(
    /**
     * Turns the new picture's sRGB levels into the old one's: red, green and blue for each of [Curves.STEPS] levels.
     * A curve rather than a factor, because phones also brighten the dark parts more through one lens than another.
     */
    val curve: FloatArray,
    /** How much brighter the middle tones of red, green and blue became, in stops. */
    val stops: FloatArray,
    /** The most that any common tone changed, in stops. */
    private val most: Float,
    /** Where the view moved, as a share of the width and height. 0 where the picture has too little detail to tell. */
    val x: Float,
    val y: Float,
    /** How far from the middle things are now, as a multiple of before. Over 1 if the view got closer. */
    val scale: Float,
    /** How far apart the middle half of all places is, in stops. Another lens also draws fine detail differently. */
    private val spread: Float,
    /** How much of the change is left in the parts of the picture after [curve]. 0 is none, 1 is all. */
    private val left: Float,
) {
    /** Whether [curve] makes the two pictures more alike all over. Something that moved into view cannot be undone so. */
    val helps: Boolean get() = left < 0.85f

    /** A cut in light over the whole picture. Something moving through it changes only a part. */
    val isSudden: Boolean get() = most > 0.05f && left < 0.6f

    /** Another lens never shows the view at quite the same size. */
    val looksLikeLens: Boolean get() = helps && abs(scale - 1) > 0.02f

    override fun toString() =
        "stops ${stops.joinToString { "%.3f".format(it) }}, most %.3f, moved %.4f %.4f, scale %.4f, spread %.3f, left %.2f"
            .format(most, x, y, scale, spread, left)

    companion object {
        /** A quick look at two rough pictures, which may be wrong. [between] is certain but slower. */
        internal fun mayHaveJumped(before: IntArray, now: IntArray): Boolean {
            val stops = FloatArray(3)
            for (i in 0..2) {
                val changes = Changes(before.size / 2)
                for (place in before.indices step 2) changes.add(before[place], now[place], 16 - 8 * i)
                stops[i] = changes.middle() ?: return false
            }
            val brightness = stops.average().toFloat()
            return abs(brightness) > 0.05f || stops.any { abs(it - brightness) > 0.03f }
        }

        /** Compares two pictures of [LensMatch.WIDTH] by [LensMatch.HEIGHT]. Null if they show too different things. */
        fun between(before: IntArray, now: IntArray): LensStep? {
            val found = lineUp(before, now)
            val view = found ?: View(1f, 0f, 0f)
            val width = LensMatch.WIDTH
            val height = LensMatch.HEIGHT
            val columns = view.columns(width)
            val rows = view.rows(height)
            val curve = FloatArray(Curves.STEPS * 3)
            val stops = FloatArray(3)
            var most = 0f
            var spread = 0f
            var changed = 0f
            var left = 0f
            for (colour in 0..2) {
                val shift = 16 - 8 * colour
                val old = Levels()
                val new = Levels()
                for (y in 0 until height) for (x in y * 3 % 4 until width step 4) {
                    if (rows[y] < 0 || columns[x] < 0) continue
                    old.add((before[y * width + x] shr shift) and 0xFF)
                    new.add((now[rows[y] * width + columns[x]] shr shift) and 0xFF)
                }
                if (old.count < width * height / 16) return null
                val levels = new.curveTo(old)
                for (i in 0 until Curves.STEPS) curve[i * 3 + colour] = levels[i]
                for (share in TONES) {
                    val step = -stopsOf(levels, new.at(share))
                    most = maxOf(most, abs(step))
                    if (share == 0.5f) stops[colour] = step
                }

                // What each part of the picture changed by, before and after the curve.
                val undone = FloatArray(256) { stopsOf(levels, it.toFloat()) }
                val all = Changes(before.size / 8)
                val parts = Array(PARTS * PARTS) { Changes(before.size / 4 / (PARTS * PARTS)) }
                val after = Array(PARTS * PARTS) { Changes(before.size / 4 / (PARTS * PARTS)) }
                for (y in 0 until height) for (x in y * 3 % 8 until width step 8) {
                    if (rows[y] < 0 || columns[x] < 0) continue
                    val from = before[y * width + x]
                    val to = now[rows[y] * width + columns[x]]
                    val part = y * PARTS / height * PARTS + x * PARTS / width
                    all.add(from, to, shift)
                    parts[part].add(from, to, shift)
                    after[part].add(from, to, shift, undone)
                }
                all.middle() ?: return null
                spread = maxOf(spread, all.spread())
                for (i in parts.indices) {
                    changed += abs(parts[i].middle() ?: continue)
                    left += abs(after[i].middle() ?: 0f)
                }
            }
            if (spread > if (found == null) MOST_SPREAD_UNMOVED else MOST_SPREAD) return null
            return LensStep(
                curve, stops, most, view.dx / width, view.dy / height, view.scale, spread,
                left = if (changed > 0f) left / changed else 1f,
            )
        }

        /** How many stops [curve] adds at [level]. */
        private fun stopsOf(curve: FloatArray, level: Float): Float {
            val at = level / 255f * (Curves.STEPS - 1)
            val low = minOf(at.toInt(), Curves.STEPS - 2)
            val out = curve[low] + (curve[low + 1] - curve[low]) * (at - low)
            return stops(out * 255f) - stops(level)
        }

        private fun stops(level: Float): Float {
            val at = level.coerceIn(0f, 255f)
            val low = minOf(at.toInt(), 254)
            return STOPS[low] + (STOPS[low + 1] - STOPS[low]) * (at - low)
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

        /** Where the same things are in two pictures, by trying places on small copies first. Null if that cannot be told. */
        private fun lineUp(before: IntArray, now: IntArray): View? {
            val old = Tones.of(before)
            val new = Tones.of(now)
            val oldHalf = old.half()
            val newHalf = new.half()

            val oldQuarter = oldHalf.half()
            val newQuarter = newHalf.half()

            // Two pictures through the same lens hardly differ, and looking close by is enough. Two lenses can look
            // that much alike too, except for the size.
            val close = Search(oldQuarter, newQuarter, every = 2).apply { around(View(1f, 0f, 0f), 1) }
            if (close.least < SAME) {
                val half = Search(oldHalf, newHalf, every = 4)
                for (scale in SCALES) half.around(close.best.twice().scaled(scale - 1), 1)
                if (half.best.scale == 1f) {
                    val near = Search(old, new, every = 8)
                    for (more in ZOOMS) near.around(half.best.twice().scaled(more / 2), 1)
                    return refine(near)
                }
            }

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
            if (roughs.minOf { it.least } > MOST_LIKE_ELSEWHERE * roughs.map { it.average }.average()) return null

            // So small, the pictures do not show the scale well. So look at the best places once more.
            val half = Search(oldHalf, newHalf, every = 4)
            for (rough in roughs.sortedBy { it.least }.take(3)) half.around(rough.best.twice(), 1)
            val around = half.best
            for (more in ZOOMS) half.around(View(around.scale + more, around.dx, around.dy), 1)
            val near = Search(old, new, every = 8)
            val closer = half.best.twice()
            for (more in ZOOMS) near.around(View(closer.scale + more / 2, closer.dx, closer.dy), 1)
            return refine(near)
        }

        /** The lowest point between the pixels, from the best one and its neighbours. */
        private fun refine(near: Search): View {
            val best = near.best
            val low = near.least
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
        /** Without lining up, a large spread means that the places do not belong together. */
        private const val MOST_SPREAD_UNMOVED = 0.4f
        /** How badly two pictures through the same lens may fit, where unrelated ones come to about 0.8. */
        private const val SAME = 0.2f
        /** The tones that say how much changed, as shares of the picture that are darker. */
        private val TONES = floatArrayOf(0.2f, 0.35f, 0.5f, 0.65f, 0.8f)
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
        private val differences = FloatArray(before.shares.size)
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

        /** How badly the two fit, whatever the difference in brightness. Called often, so it is kept plain. */
        fun difference(view: View): Float {
            val width = before.width
            val columns = view.columns(width)
            val rows = view.rows(before.height)
            val old = before.shares
            val new = now.shares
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

    /**
     * The green of a picture, which carries most of the detail, as how much of the picture is darker. That stays
     * the same when a lens makes some tones brighter than others.
     */
    private class Tones(val shares: FloatArray, val width: Int, val height: Int) {
        fun half() = Tones(
            FloatArray(shares.size / 4) {
                val corner = it / (width / 2) * 2 * width + it % (width / 2) * 2
                (shares[corner] + shares[corner + 1] + shares[corner + width] + shares[corner + width + 1]) / 4
            },
            width / 2, height / 2,
        )

        companion object {
            fun of(pixels: IntArray): Tones {
                val levels = Levels()
                for (argb in pixels) levels.add((argb shr 8) and 0xFF)
                val shares = FloatArray(256) { 4 * levels.darkerThan(it + 0.5f) }
                return Tones(FloatArray(pixels.size) { shares[(pixels[it] shr 8) and 0xFF] }, LensMatch.WIDTH, LensMatch.HEIGHT)
            }
        }
    }

    /** How many places have each level of one colour. */
    private class Levels {
        private val counts = IntArray(256)
        var count = 0
            private set

        fun add(level: Int) {
            counts[level]++
            count++
        }

        /** The share of places darker than [level], where each whole level covers half a step to both sides. */
        fun darkerThan(level: Float): Float {
            var darker = 0
            for (i in 0 until 256) {
                if (i + 0.5f <= level) darker += counts[i] else return (darker + counts[i] * maxOf(level - i + 0.5f, 0f)) / count
            }
            return 1f
        }

        /** The level that a [share] of all places is darker than. */
        fun at(share: Float): Float {
            val wanted = share * count
            var darker = 0
            for (i in 0 until 256) {
                if (counts[i] > 0 && darker + counts[i] >= wanted) {
                    return (i - 0.5f + (wanted - darker) / counts[i]).coerceIn(0f, 255f)
                }
                darker += counts[i]
            }
            return 255f
        }

        /** The sRGB curve, from 0 to 1, that gives this picture the tones of [other], if both show the same things. */
        fun curveTo(other: Levels): FloatArray {
            val darkest = at(EDGE)
            val brightest = at(1 - EDGE)
            // Too few places are darker or brighter than these to tell, so those change like their neighbours.
            val atDarkest = ratio(darkest, other.at(EDGE))
            val atBrightest = ratio(brightest, other.at(1 - EDGE))
            val moved = FloatArray(Curves.STEPS) {
                val level = it * 255f / (Curves.STEPS - 1)
                val to = when {
                    level <= darkest -> LookMath.toEncoded(LookMath.toLinear(level / 255f) * atDarkest) * 255f
                    level >= brightest -> LookMath.toEncoded(LookMath.toLinear(level / 255f) * atBrightest) * 255f
                    else -> other.at(darkerThan(level))
                }
                (to - level) / 255f
            }
            val curve = FloatArray(Curves.STEPS)
            for (i in curve.indices) {
                val smooth = (moved[maxOf(i - 1, 0)] + 2 * moved[i] + moved[minOf(i + 1, curve.size - 1)]) / 4
                val value = (i / (Curves.STEPS - 1f) + smooth).coerceIn(0f, 1f)
                // A darker tone never becomes the brighter one.
                curve[i] = if (i == 0) 0f else maxOf(value, curve[i - 1])
            }
            return curve
        }

        private fun ratio(from: Float, to: Float) =
            LookMath.toLinear(maxOf(to, 4f) / 255f) / LookMath.toLinear(maxOf(from, 4f) / 255f)

        private companion object {
            const val EDGE = 0.03f
        }
    }

    /** How much one colour changed at many places. */
    private class Changes(private val places: Int) {
        private val stops = FloatArray(places)
        private var count = 0

        /** [undone] is what a curve adds to each new level. */
        fun add(before: Int, now: Int, shift: Int, undone: FloatArray? = null) {
            val from = (before shr shift) and 0xFF
            val to = (now shr shift) and 0xFF
            // Too dark to tell, or too bright to have kept its colour.
            if (from in 8..244 && to in 8..244) stops[count++] = STOPS[to] - STOPS[from] + (undone?.get(to) ?: 0f)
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
