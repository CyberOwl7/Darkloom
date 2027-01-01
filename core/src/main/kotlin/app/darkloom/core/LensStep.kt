package app.darkloom.core

import kotlin.math.abs
import kotlin.math.log2

/**
 * What changed between two pictures of nearly the same view. Places are compared only after lining the pictures up:
 * comparing the whole pictures would mistake a bright wall coming into view for a brighter lens.
 */
class LensStep private constructor(
    /** How much brighter red, green and blue became, in stops. 0 if the parts of the picture disagree about it. */
    val stops: FloatArray,
    /** Where the view moved, as a share of the width and height. 0 where the picture has too little detail to tell. */
    val x: Float,
    val y: Float,
    /** How far apart the middle half of all places is, in stops. Another lens also draws fine detail differently. */
    private val spread: Float,
    /** How much of the change is left in the parts of the picture when [stops] are taken away. 0 is none, 1 is all. */
    private val left: Float,
) {
    /** A cut in light over the whole picture. Something moving through it changes only a part. */
    val isSudden: Boolean get() = isSudden(stops)

    override fun toString() =
        "stops ${stops.joinToString { "%.3f".format(it) }}, moved %.4f %.4f, spread %.3f, left %.2f".format(x, y, spread, left)

    companion object {
        /** A quick look at two rough pictures, which may be wrong. [between] is certain but slower. */
        internal fun mayHaveJumped(before: IntArray, now: IntArray): Boolean {
            val stops = FloatArray(3)
            for (i in 0..2) {
                val changes = Changes(before.size)
                for (place in before.indices) changes.add(before[place], now[place], 16 - 8 * i)
                stops[i] = changes.middle() ?: return false
            }
            return isSudden(stops)
        }

        /** Compares two pictures of [LensMatch.WIDTH] by [LensMatch.HEIGHT]. Null if they show too different things. */
        fun between(before: IntArray, now: IntArray): LensStep? {
            val view = lineUp(before, now)
            val width = LensMatch.WIDTH
            val height = LensMatch.HEIGHT
            var spread = 0f
            var changed = 0f
            var left = 0f
            val stops = FloatArray(3) { colour ->
                val changes = Changes(before.size / 2)
                val parts = Array(PARTS * PARTS) { Changes(before.size / 2 / (PARTS * PARTS)) }
                for (y in 0 until height) for (x in y % 2 until width step 2) {
                    val from = view.place(x, y, width, height)
                    if (from < 0) continue
                    changes.add(before[y * width + x], now[from], 16 - 8 * colour)
                    parts[y * PARTS / height * PARTS + x * PARTS / width].add(before[y * width + x], now[from], 16 - 8 * colour)
                }
                val middle = changes.middle() ?: return null
                spread = maxOf(spread, changes.spread())
                for (part in parts.mapNotNull { it.middle() }) {
                    changed += abs(part)
                    left += abs(part - middle)
                }
                middle
            }
            if (spread > MOST_SPREAD) return null
            // A brighter lens is brighter everywhere. If the parts disagree, a correction could make things worse.
            val share = if (changed > 0f) left / changed else 1f
            val agreed = if (share < MOST_LEFT) stops else FloatArray(3)
            return LensStep(agreed, view.dx / width, view.dy / height, spread, share)
        }

        private fun isSudden(stops: FloatArray): Boolean {
            val brightness = stops.average().toFloat()
            return abs(brightness) > 0.05f || stops.any { abs(it - brightness) > 0.03f }
        }

        /** Where the same things are in two pictures, by trying places on small copies first. */
        private fun lineUp(before: IntArray, now: IntArray): View {
            val old = Tones.of(before)
            val new = Tones.of(now)
            val oldHalf = old.half()
            val newHalf = new.half()
            val oldQuarter = oldHalf.half()
            val newQuarter = newHalf.half()

            val tried = SCALES.flatMap { scale ->
                (-REACH..REACH).flatMap { dy -> (-REACH..REACH).map { dx -> View(scale, dx.toFloat(), dy.toFloat()) } }
            }.map { it to difference(oldQuarter, newQuarter, it, every = 1) }
            val (rough, least) = tried.minBy { it.second }
            // A plain wall, or a scene with much movement, fits everywhere about as well.
            if (least > MOST_LIKE_ELSEWHERE * tried.map { it.second }.average()) return View(1f, 0f, 0f)

            val half = rough.twice().around(0.015f).minBy { difference(oldHalf, newHalf, it, every = 1) }
            val near = half.twice().around(0.0075f).associateWith { difference(old, new, it, every = 2) }
            val (best, low) = near.minBy { it.value }

            /** The lowest point between the pixels, from the best one and its neighbours. */
            fun between(left: View, right: View): Float {
                val a = difference(old, new, left, every = 2)
                val b = difference(old, new, right, every = 2)
                val curve = a + b - 2 * low
                return if (curve <= 0f) 0f else ((a - b) / (2 * curve)).coerceIn(-0.5f, 0.5f)
            }
            return View(
                best.scale,
                best.dx + between(best.moved(-1, 0), best.moved(1, 0)),
                best.dy + between(best.moved(0, -1), best.moved(0, 1)),
            )
        }

        /** How badly two pictures fit, in stops, whatever the difference in brightness. */
        private fun difference(before: Tones, now: Tones, view: View, every: Int): Float {
            val differences = FloatArray(before.stops.size)
            var count = 0
            var sum = 0f
            for (y in 0 until before.height step every) for (x in 0 until before.width step every) {
                val from = view.place(x, y, before.width, before.height)
                if (from < 0) continue
                val difference = now.stops[from] - before.stops[y * before.width + x]
                differences[count++] = difference
                sum += difference
            }
            if (count == 0) return Float.MAX_VALUE
            val middle = sum / count
            var left = 0f
            for (i in 0 until count) left += minOf(abs(differences[i] - middle), 1f)
            return left / count
        }

        /** How much the zoom may move from one picture to the next. */
        private val SCALES = floatArrayOf(1f, 0.97f, 1.03f, 0.94f, 1.06f)
        /** How far the view is searched, in 1/32 of the width. */
        private const val REACH = 3
        // From recordings with a real phone: lined up well, two lenses gave a spread of 0.9 and a fit of 0.7.
        private const val MOST_SPREAD = 1.2f
        private const val MOST_LIKE_ELSEWHERE = 0.8f
        /** The picture is divided into this many parts each way, to see whether all changed alike. */
        private const val PARTS = 4
        private const val MOST_LEFT = 0.6f
    }

    /** A place in the old picture is found in the new one by scaling around the middle and then moving. In pixels. */
    private class View(val scale: Float, val dx: Float, val dy: Float) {
        fun place(x: Int, y: Int, width: Int, height: Int): Int {
            val fromX = (x + 0.5f - width / 2f) * scale + width / 2f + dx
            val fromY = (y + 0.5f - height / 2f) * scale + height / 2f + dy
            if (fromX < 0 || fromY < 0 || fromX >= width || fromY >= height) return -1
            return fromY.toInt() * width + fromX.toInt()
        }

        fun twice() = View(scale, dx * 2, dy * 2)
        fun moved(x: Int, y: Int) = View(scale, dx + x, dy + y)
        fun around(zoom: Float) = listOf(0f, -zoom, zoom).flatMap { more ->
            (-1..1).flatMap { y -> (-1..1).map { x -> View(scale + more, dx + x, dy + y) } }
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
            if (from in 13..244 && to in 13..244) stops[count++] = STOPS[to] - STOPS[from]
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
