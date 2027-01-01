package app.darkloom.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow

/**
 * Hides the jump in brightness and colour when another lens takes over. It compares each picture with the
 * one before. At a change of lens it gives the new lens the old one's brightness and colour, then lets go
 * over a few seconds, so nothing stays tinted. Give it every picture, on one thread.
 *
 * [clockGapNs] is how far the clock of [lensChanged] may run ahead of the pictures' clock. Android has a
 * clock that stops while the phone sleeps and one that does not, and a camera may mix them.
 */
class LensMatch(private val clockGapNs: () -> Long = { 0L }) {
    /** Set while the zoom moves. A sudden change is then taken for a new lens even before the phone says so. */
    @Volatile
    var isZooming = false

    private val changes = ArrayDeque<Long>()

    // Everything below is used only on the pictures' thread.
    private var before: FloatArray? = null
    private var beforeNs = 0L
    private var alertUntilNs = Long.MIN_VALUE
    /** Red, green and blue, in stops. */
    private val match = FloatArray(3)

    /** Call it when the phone reports that the picture taken at [timestampNs] is the first from another lens. */
    fun lensChanged(timestampNs: Long) {
        synchronized(changes) { changes += timestampNs }
    }

    /**
     * What to multiply this picture's linear red, green and blue by. [pixels] is a small copy of it, as
     * sRGB-encoded ARGB, always the same size.
     */
    fun gainFor(pixels: IntArray, timestampNs: Long): FloatArray {
        val now = stopsOf(pixels)
        val last = before?.takeIf { it.size == now.size && timestampNs > beforeNs }
        val isNewLens = last != null && takeChange(timestampNs)
        if (last != null) {
            val fade = exp(-(timestampNs - beforeNs) / FADE_NS)
            for (i in match.indices) match[i] *= fade
        }
        // Keep looking for a moment: exposure set by hand is adjusted to the new lens a few pictures later.
        if (isZooming || isNewLens) alertUntilNs = timestampNs + ALERT_NS
        if (last != null && timestampNs <= alertUntilNs) {
            val step = Step.between(last, now)
            if (step != null && (isNewLens || step.isSudden)) hide(step)
        }
        before = now
        beforeNs = timestampNs
        return FloatArray(3) { 2f.pow(match[it]) }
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
            if (at > beforeNs + TIMESTAMP_SLACK_NS) isNew = true
        }
        isNew
    }

    /** How much brighter one picture is than another, in stops per colour. */
    private class Step(val stops: FloatArray, private val spread: Float) {
        /** A cut in light over the whole picture. Something moving through it changes only a part. */
        val isSudden: Boolean get() {
            val brightness = stops.average().toFloat()
            val colour = stops.maxOf { abs(it - brightness) }
            return (abs(brightness) > 0.12f || colour > 0.06f) && spread < maxOf(abs(brightness), colour) / 2
        }

        companion object {
            fun between(before: FloatArray, now: FloatArray): Step? {
                val places = before.size / 3
                // Too dark to tell, or too bright to have kept its colour.
                val usable = (0 until places).filter { place ->
                    (0..2).all { before[place * 3 + it] in DARKEST..BRIGHTEST && now[place * 3 + it] in DARKEST..BRIGHTEST }
                }
                if (usable.size < places / 10) return null
                // The middle value ignores the parts where something moved.
                val stops = FloatArray(3) { i -> middle(usable.size) { now[usable[it] * 3 + i] - before[usable[it] * 3 + i] } }
                val spread = middle(usable.size) { abs(now[usable[it] * 3 + 1] - before[usable[it] * 3 + 1] - stops[1]) }
                return Step(stops, spread)
            }

            private inline fun middle(size: Int, value: (Int) -> Float): Float {
                val all = FloatArray(size) { value(it) }
                all.sort()
                return all[size / 2]
            }
        }
    }

    private companion object {
        const val FADE_NS = 1.2e9f
        const val ALERT_NS = 1_000_000_000L
        const val CLOCKS_AGREE_NS = 2_000_000_000L
        const val TIMESTAMP_SLACK_NS = 1_000_000L
        const val MOST_BRIGHTNESS = 2f
        const val MOST_COLOUR = 0.4f
        val DARKEST = log2(LookMath.toLinear(0.05f))
        val BRIGHTEST = log2(LookMath.toLinear(0.96f))

        val STOPS = FloatArray(256) { if (it == 0) -20f else log2(LookMath.toLinear(it / 255f)) }

        /** Every second pixel is plenty. */
        fun stopsOf(pixels: IntArray) = FloatArray(pixels.size / 2 * 3) {
            STOPS[(pixels[it / 3 * 2] shr (16 - it % 3 * 8)) and 0xFF]
        }
    }
}
