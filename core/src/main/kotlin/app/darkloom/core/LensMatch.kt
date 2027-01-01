package app.darkloom.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow

/**
 * Hides the jump when another lens takes over. Each picture is compared with the one before. At a change of
 * lens the new one is given the old one's brightness, colour and position, and then let go over a moment, so
 * nothing stays tinted or moved. Give it every picture, on one thread.
 *
 * [clockGapNs] is how far the clock of [lensChanged] may run ahead of the pictures' clock. Android has a
 * clock that stops while the phone sleeps and one that does not, and a camera may mix them. [onHidden] hears
 * what was done, for tests.
 */
class LensMatch(private val onHidden: (String) -> Unit = {}, private val clockGapNs: () -> Long = { 0L }) {
    /** How to draw one picture. */
    class Correction(
        /** What to multiply linear red, green and blue by. */
        val gain: FloatArray,
        /** How much to enlarge the picture around its middle. */
        val zoom: Float,
        /** Where to move the view, as a share of the picture's width and height. */
        val x: Float,
        val y: Float,
    )

    /** Set while the zoom moves. A sudden change is then taken for a new lens even before the phone says so. */
    @Volatile
    var isZooming = false

    /**
     * Set while the zoom is about to reach another lens. Lenses sit side by side, so the view moves a little.
     * Moving it back needs some picture beyond the edges, which comes from enlarging it slightly in time.
     */
    @Volatile
    var isNearChange = false

    private val changes = ArrayDeque<Long>()

    // Everything below is used only on the pictures' thread.
    private var before: Picture? = null
    private var beforeNs = 0L
    private var alertUntilNs = Long.MIN_VALUE
    /** Red, green and blue, in stops. */
    private val match = FloatArray(3)
    private var enlarged = 0f
    private var x = 0f
    private var y = 0f

    /** Call it when the phone reports that the picture taken at [timestampNs] is the first from another lens. */
    fun lensChanged(timestampNs: Long) {
        synchronized(changes) { changes += timestampNs }
    }

    /** [pixels] is a small copy of the picture, as sRGB-encoded ARGB, [width] wide and always the same size. */
    fun next(pixels: IntArray, width: Int, timestampNs: Long): Correction {
        val now = Picture(pixels, width)
        val last = before?.takeIf { it.pixels.size == pixels.size && timestampNs > beforeNs }
        val isReported = last != null && takeChange(timestampNs)
        if (last != null) relax((timestampNs - beforeNs) / 1e9f)
        // Keep looking for a moment: exposure set by hand is adjusted to the new lens a few pictures later.
        if (isZooming || isReported) alertUntilNs = timestampNs + ALERT_NS
        if (last != null && timestampNs <= alertUntilNs) {
            val step = Step.between(last, now)
            if (isReported || step?.isSudden == true) {
                if (step != null) hide(step)
                val move = if (isNearChange || enlarged > 0.01f) moveBetween(last, now, step) else null
                if (move != null) {
                    x += move.first
                    y += move.second
                }
                onHidden(
                    "${if (isReported) "reported" else "seen"}: stops ${step?.stops?.joinToString { "%.3f".format(it) }}, " +
                        "moved ${move?.let { "%.4f %.4f".format(it.first, it.second) }}, enlarged %.3f".format(enlarged),
                )
            }
        }
        before = now
        beforeNs = timestampNs
        // Never show what lies beyond the edges.
        val room = (1 - 1 / (1 + enlarged)) / 2
        x = x.coerceIn(-room, room)
        y = y.coerceIn(-room, room)
        return Correction(FloatArray(3) { 2f.pow(match[it]) }, 1 + enlarged, x, y)
    }

    private fun relax(seconds: Float) {
        for (i in match.indices) match[i] *= exp(-seconds / LIGHT_FADE)
        x *= exp(-seconds / PLACE_FADE)
        y *= exp(-seconds / PLACE_FADE)
        val wanted = if (isNearChange) ROOM else 0f
        enlarged += (wanted - enlarged) * (1 - exp(-seconds / if (isNearChange) ENLARGE_TIME else SHRINK_TIME))
    }

    private fun hide(step: Step) {
        for (i in match.indices) match[i] -= step.stops[i]
        val brightness = match.average().toFloat()
        for (i in match.indices) {
            val colour = (match[i] - brightness).coerceIn(-MOST_COLOUR, MOST_COLOUR)
            match[i] = brightness.coerceIn(-MOST_BRIGHTNESS, MOST_BRIGHTNESS) + colour
        }
    }

    /**
     * Whether another lens took this picture and not the one before. News that comes too late is dropped,
     * because the jump has been seen by then and hiding it now would make a second one.
     */
    private fun takeChange(timestampNs: Long): Boolean = synchronized(changes) {
        var isNew = false
        while (changes.isNotEmpty()) {
            val first = changes.first()
            val at = if (abs(first - timestampNs) < CLOCKS_AGREE_NS) first else first - clockGapNs()
            if (at > timestampNs + TIMESTAMP_SLACK_NS) break
            changes.removeFirst()
            if (at > beforeNs + TIMESTAMP_SLACK_NS) isNew = true else onHidden("report came ${(beforeNs - at) / 1_000_000} ms late")
        }
        isNew
    }

    private class Picture(val pixels: IntArray, val width: Int) {
        val height = pixels.size / width

        /** For red, green and blue: the brightness that each of [SHARES] of the picture is darker than, in stops. */
        val levels: List<FloatArray> by lazy(LazyThreadSafetyMode.NONE) {
            listOf(16, 8, 0).map { shift ->
                val counts = IntArray(256)
                for (argb in pixels) counts[(argb shr shift) and 0xFF]++
                var level = 0
                var darker = 0
                FloatArray(SHARES.size) { i ->
                    val wanted = SHARES[i] * pixels.size
                    while (level < 255 && darker + counts[level] < wanted) darker += counts[level++]
                    val exact = level - 0.5f + (wanted - darker) / counts[level].coerceAtLeast(1)
                    // Too dark to tell, or too bright to have kept its colour.
                    if (level in 12..244) log2(LookMath.toLinear(exact / 255f)) else Float.NaN
                }
            }
        }

        fun green(place: Int) = STOPS[(pixels[place] shr 8) and 0xFF]
    }

    /** How much brighter one picture is than another, in stops per colour. */
    private class Step(val stops: FloatArray, private val spread: Float) {
        /** A cut in light over the whole picture. Something moving through it changes only a part. */
        val isSudden: Boolean get() {
            val brightness = stops.average().toFloat()
            val colour = stops.maxOf { abs(it - brightness) }
            return (abs(brightness) > 0.05f || colour > 0.03f) && spread < 0.02f + maxOf(abs(brightness), colour) / 2
        }

        companion object {
            /** Compares how much of each picture is how bright. Unlike single places, that hardly changes as the view moves. */
            fun between(before: Picture, now: Picture): Step? {
                val differences = (0..2).map { colour ->
                    SHARES.indices.map { now.levels[colour][it] - before.levels[colour][it] }.filter { !it.isNaN() }.sorted()
                }
                if (differences.any { it.size < SHARES.size / 3 }) return null
                // The middle half ignores the parts where something moved.
                fun List<Float>.middle() = subList(size / 4, size - size / 4)
                return Step(
                    stops = FloatArray(3) { differences[it].middle().average().toFloat() },
                    spread = differences.maxOf { it[it.size * 9 / 10] - it[it.size / 10] },
                )
            }
        }
    }

    private companion object {
        /** Seconds for most of each correction to go away. */
        const val LIGHT_FADE = 1.2f
        const val PLACE_FADE = 0.5f
        const val ENLARGE_TIME = 0.15f
        const val SHRINK_TIME = 0.8f
        const val ROOM = 0.08f
        const val ALERT_NS = 1_000_000_000L
        const val CLOCKS_AGREE_NS = 2_000_000_000L
        const val TIMESTAMP_SLACK_NS = 1_000_000L
        const val MOST_BRIGHTNESS = 2f
        const val MOST_COLOUR = 0.4f

        val SHARES = FloatArray(33) { 0.1f + 0.8f * it / 32 }
        val STOPS = FloatArray(256) { log2(LookMath.toLinear(maxOf(it, 4) / 255f)) }

        /** How much one picture may be enlarged against the one before, because the zoom moves at the same time. */
        val SCALES = floatArrayOf(1f, 0.97f, 1.03f, 0.94f, 1.06f, 0.91f, 1.09f)
        /** How far the view is searched, as a share of the width. */
        const val REACH = 0.07f

        /** Where the view has to move in [now] to show what [before] showed, or null if that cannot be told. */
        fun moveBetween(before: Picture, now: Picture, step: Step?): Pair<Float, Float>? {
            val width = now.width
            val height = now.height
            val brighter = step?.stops?.get(1) ?: 0f
            val reach = (REACH * width).toInt()

            fun difference(dx: Int, dy: Int, scale: Float, every: Int): Float {
                var sum = 0f
                var count = 0
                for (y in reach until height - reach step every) {
                    val fromY = ((y - height / 2) * scale + height / 2 + 0.5f).toInt() + dy
                    if (fromY !in 0 until height) continue
                    for (x in reach until width - reach step every) {
                        val fromX = ((x - width / 2) * scale + width / 2 + 0.5f).toInt() + dx
                        if (fromX !in 0 until width) continue
                        sum += minOf(abs(now.green(fromY * width + fromX) - brighter - before.green(y * width + x)), 1f)
                        count++
                    }
                }
                return if (count == 0) Float.MAX_VALUE else sum / count
            }

            var scale = 1f
            var bestX = 0
            var bestY = 0
            var best = Float.MAX_VALUE
            for (tried in SCALES) for (dy in -reach..reach step 2) for (dx in -reach..reach step 2) {
                val difference = difference(dx, dy, tried, every = 4)
                if (difference < best) {
                    best = difference
                    scale = tried
                    bestX = dx
                    bestY = dy
                }
            }
            val around = (-2..2).flatMap { dy -> (-2..2).map { dx -> Pair(bestX + dx, bestY + dy) } }
                .associateWith { (dx, dy) -> difference(dx, dy, scale, every = 2) }
            val (atX, atY) = around.minBy { it.value }.key
            best = around.getValue(Pair(atX, atY))
            // A plain wall, or a scene with much movement, fits everywhere about as well.
            if (best > 0.8f * difference(0, 0, scale, every = 2)) return null

            /** The lowest point between the pixels, from the best one and its neighbours. */
            fun between(low: Float, high: Float): Float {
                val curve = low + high - 2 * best
                return if (curve <= 0f) 0f else ((low - high) / (2 * curve)).coerceIn(-0.5f, 0.5f)
            }
            val exactX = atX + between(difference(atX - 1, atY, scale, 2), difference(atX + 1, atY, scale, 2))
            val exactY = atY + between(difference(atX, atY - 1, scale, 2), difference(atX, atY + 1, scale, 2))
            return Pair(exactX / width, exactY / height)
        }
    }
}
