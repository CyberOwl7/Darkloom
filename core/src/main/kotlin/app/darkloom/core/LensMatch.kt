package app.darkloom.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * Hides the jump when another lens takes over. At a change of lens the first picture is compared with the last
 * one of the old lens. It is then given the old one's brightness, colour and position, and let go over a moment,
 * so nothing stays tinted or moved. When the two cannot be compared with certainty, nothing is done: many phones
 * match their lenses well already, and a wrong correction is a jump of its own. Use it on one thread.
 *
 * [clockGapNs] is how far the clock of [lensChanged] may run ahead of the pictures' clock. Android has a
 * clock that stops while the phone sleeps and one that does not, and a camera may mix them. [onHidden] hears
 * what was done, for tests.
 */
class LensMatch(private val onHidden: (String) -> Unit = {}, private val clockGapNs: () -> Long = { 0L }) {
    /** Small copies of the newest picture and the one before it, as sRGB-encoded ARGB. Reading one takes time. */
    interface Pictures {
        /** The newest picture, [ROUGH_WIDTH] by [ROUGH_HEIGHT]. */
        fun rough(): IntArray

        /** The newest picture, [WIDTH] by [HEIGHT]. */
        fun now(): IntArray

        /** The picture before it, [WIDTH] by [HEIGHT]. */
        fun before(): IntArray
    }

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

    /**
     * Set while the zoom is about to reach another lens. A sudden change is then taken for the new lens even before
     * the phone says so. Lenses also sit side by side, so the view moves a little. Moving it back needs some
     * picture beyond the edges, which comes from enlarging it slightly in time.
     */
    @Volatile
    var isNearChange = false

    private val changes = ArrayDeque<Long>()

    // Everything below is used only on the pictures' thread.
    private var beforeNs = Long.MIN_VALUE
    private var roughBefore: IntArray? = null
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

    /** Call it for every picture. It reads [pictures] only around a change of lens. */
    fun next(pictures: Pictures, timestampNs: Long): Correction {
        val hasBefore = beforeNs != Long.MIN_VALUE && timestampNs > beforeNs
        val isReported = hasBefore && takeChange(timestampNs)
        if (hasBefore) relax((timestampNs - beforeNs) / 1e9f)
        // Keep looking for a moment: exposure set by hand is adjusted to the new lens a few pictures later.
        if (isNearChange || isReported) alertUntilNs = timestampNs + ALERT_NS
        if (timestampNs <= alertUntilNs) {
            val rough = pictures.rough()
            val last = roughBefore
            val isSuspect = last != null && LensStep.mayHaveJumped(last, rough)
            if (hasBefore && (isReported || isSuspect)) compare(pictures, isReported)
            roughBefore = rough
        } else {
            roughBefore = null
        }
        beforeNs = timestampNs
        // Never show what lies beyond the edges.
        val room = (1 - 1 / (1 + enlarged)) / 2
        x = x.coerceIn(-room, room)
        y = y.coerceIn(-room, room)
        return Correction(FloatArray(3) { 2f.pow(match[it]) }, 1 + enlarged, x, y)
    }

    private fun compare(pictures: Pictures, isReported: Boolean) {
        val started = System.nanoTime()
        val step = LensStep.between(pictures.before(), pictures.now())
        if (!isReported && step?.isSudden != true) return
        if (step != null) {
            hide(step)
            x += step.x
            y += step.y
        }
        val how = if (isReported) "reported" else "seen"
        onHidden("$how: ${step ?: "cannot tell"}, enlarged %.3f, took %.1f ms".format(enlarged, (System.nanoTime() - started) / 1e6))
    }

    private fun relax(seconds: Float) {
        for (i in match.indices) match[i] *= exp(-seconds / LIGHT_FADE)
        x *= exp(-seconds / PLACE_FADE)
        y *= exp(-seconds / PLACE_FADE)
        val wanted = if (isNearChange) ROOM else 0f
        enlarged += (wanted - enlarged) * (1 - exp(-seconds / if (isNearChange) ENLARGE_TIME else SHRINK_TIME))
    }

    private fun hide(step: LensStep) {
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

    companion object {
        const val WIDTH = 128
        const val HEIGHT = 96
        const val ROUGH_WIDTH = WIDTH / 2
        const val ROUGH_HEIGHT = HEIGHT / 2

        /** Seconds for most of each correction to go away. */
        private const val LIGHT_FADE = 1.2f
        private const val PLACE_FADE = 0.5f
        private const val ENLARGE_TIME = 0.15f
        private const val SHRINK_TIME = 0.8f
        private const val ROOM = 0.08f
        private const val ALERT_NS = 1_000_000_000L
        private const val CLOCKS_AGREE_NS = 2_000_000_000L
        private const val TIMESTAMP_SLACK_NS = 1_000_000L
        private const val MOST_BRIGHTNESS = 2f
        private const val MOST_COLOUR = 0.4f
    }
}
