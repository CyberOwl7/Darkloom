package app.darkloom.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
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
        /** What becomes of each sRGB level, as in [LookStage.curve]. */
        val curve: FloatArray,
        /** How much to enlarge the picture around its middle. Never below 1. */
        val zoom: Float,
        /** Where to move the view, as a share of the picture's width and height. */
        val x: Float,
        val y: Float,
    )

    /**
     * Set while the zoom is about to reach another lens. A sudden change is then taken for the new lens even before
     * the phone says so. Lenses also sit side by side and are never quite as long as the phone says, so the view
     * moves and changes size a little. Undoing that needs some picture beyond the edges, which comes from
     * enlarging it slightly in time.
     */
    @Volatile
    var isNearChange = false

    /** How fast the zoom moves, in doublings a second. That much change in size is meant, not a jump. */
    @Volatile
    var zoomSpeed = 0f

    /** [stops] is how much brighter the new lens should be, if that can be known. */
    private class Change(val timestampNs: Long, val stops: Float?)

    private val changes = ArrayDeque<Change>()

    // Everything below is used only on the pictures' thread.
    private var beforeNs = Long.MIN_VALUE
    private var roughBefore: IntArray? = null
    private var alertUntilNs = Long.MIN_VALUE
    private val match = STRAIGHT.copyOf()
    private var enlarged = 0f
    /** What undoes the change in size, as a power of e. Over 0 shows more of the scene. */
    private var wider = 0f
    private var x = 0f
    private var y = 0f

    /**
     * Call it when the phone reports that the picture taken at [timestampNs] is the first from another lens.
     * [stops] is how much brighter its picture should be, if that can be known. It is used only if the pictures
     * themselves cannot tell.
     */
    fun lensChanged(timestampNs: Long, stops: Float? = null) {
        synchronized(changes) { changes += Change(timestampNs, stops) }
    }

    /** Call it for every picture. It reads [pictures] only around a change of lens. */
    fun next(pictures: Pictures, timestampNs: Long): Correction {
        val hasBefore = beforeNs != Long.MIN_VALUE && timestampNs > beforeNs
        val change = if (hasBefore) takeChange(timestampNs) else null
        if (hasBefore) relax((timestampNs - beforeNs) / 1e9f)
        // Keep looking for a moment: exposure set by hand is adjusted to the new lens a few pictures later.
        if (isNearChange || change != null) alertUntilNs = timestampNs + ALERT_NS
        if (timestampNs <= alertUntilNs) {
            val rough = pictures.rough()
            val last = roughBefore
            val isSuspect = last != null && LensStep.mayHaveJumped(last, rough)
            if (hasBefore && (change != null || isSuspect)) compare(pictures, change, (timestampNs - beforeNs) / 1e9f)
            roughBefore = rough
        } else {
            roughBefore = null
        }
        beforeNs = timestampNs
        // Never show what lies beyond the edges.
        wider = minOf(wider, ln(1 + enlarged))
        val shown = exp(wider) / (1 + enlarged)
        val room = (1 - shown) / 2
        x = x.coerceIn(-room, room)
        y = y.coerceIn(-room, room)
        return Correction(match.copyOf(), 1 / shown, x, y)
    }

    private fun compare(pictures: Pictures, change: Change?, seconds: Float) {
        // Read before comparing, which takes long enough for the zoom to go on or end.
        val zoomed = zoomSpeed * ln(2f) * seconds
        val near = isNearChange
        val started = System.nanoTime()
        val before = pictures.before()
        val now = pictures.now()
        val read = System.nanoTime()
        val step = LensStep.between(before, now)
        val ended = System.nanoTime()
        val isLens = near && step?.looksLikeLens == true && abs(ln(step.scale) - zoomed) > 0.02f
        if (change == null && step?.isSudden != true && !isLens) return
        if (step != null) {
            // A view that moved further than can be hidden would only drift on top of the jump.
            val room = enlarged / (1 + enlarged) / 2
            if (abs(step.x) < 2 * room && abs(step.y) < 2 * room) {
                x += step.x
                y += step.y
                // A smaller change is the zoom itself, or could not be told.
                if (abs(step.scale - 1) > 0.015f) wider += ln(step.scale) - zoomed
            }
        }
        (if (step?.helps == true) step.curve else change?.stops?.let(::darkened))?.let(::hide)
        val how = if (change != null) "reported" else "seen"
        onHidden("$how: ${step ?: "cannot tell, expected ${change?.stops}"}, enlarged %.3f, reading took %.1f ms, comparing %.1f ms"
            .format(enlarged, (read - started) / 1e6, (ended - read) / 1e6))
    }

    private fun relax(seconds: Float) {
        for (i in match.indices) match[i] = STRAIGHT[i] + (match[i] - STRAIGHT[i]) * exp(-seconds / LIGHT_FADE)
        x *= exp(-seconds / PLACE_FADE)
        y *= exp(-seconds / PLACE_FADE)
        wider *= exp(-seconds / PLACE_FADE)
        val wanted = if (!isNearChange) 0f else if (zoomSpeed > 0) ROOM_CLOSER else ROOM
        enlarged += (wanted - enlarged) * (1 - exp(-seconds / if (wanted > enlarged) ENLARGE_TIME else SHRINK_TIME))
    }

    /** The new picture first gets the tones of the last one, and then what was done to that one. */
    private fun hide(curve: FloatArray) {
        val last = match.copyOf()
        for (i in match.indices) {
            val colour = i % 3
            val at = curve[i] * (Curves.STEPS - 1)
            val low = minOf(at.toInt(), Curves.STEPS - 2)
            val from = last[low * 3 + colour]
            match[i] = from + (last[(low + 1) * 3 + colour] - from) * (at - low)
        }
    }

    /** The curve for a picture that is known to be [stops] brighter. */
    private fun darkened(stops: Float) =
        FloatArray(STRAIGHT.size) { LookMath.toEncoded(LookMath.toLinear(STRAIGHT[it]) * 2f.pow(-stops)).coerceAtMost(1f) }

    /**
     * The change if another lens took this picture and not the one before. News that comes too late is dropped,
     * because the jump has been seen by then and hiding it now would make a second one.
     */
    private fun takeChange(timestampNs: Long): Change? = synchronized(changes) {
        var new: Change? = null
        while (changes.isNotEmpty()) {
            val first = changes.first()
            val at = first.timestampNs.let { if (abs(it - timestampNs) < CLOCKS_AGREE_NS) it else it - clockGapNs() }
            if (at > timestampNs + TIMESTAMP_SLACK_NS) break
            changes.removeFirst()
            if (at > beforeNs + TIMESTAMP_SLACK_NS) new = first else onHidden("report came ${(beforeNs - at) / 1_000_000} ms late")
        }
        new
    }

    companion object {
        const val WIDTH = 128
        const val HEIGHT = 96
        const val ROUGH_WIDTH = WIDTH / 2
        const val ROUGH_HEIGHT = HEIGHT / 2

        /** Seconds for most of each correction to go away. */
        private const val LIGHT_FADE = 1.2f
        private const val PLACE_FADE = 0.5f
        private const val ENLARGE_TIME = 0.25f
        private const val SHRINK_TIME = 1.2f
        private const val ROOM = 0.1f
        /** A longer lens shows things larger than expected, and undoing that takes about 0.05 of the room. */
        private const val ROOM_CLOSER = 0.17f
        private const val ALERT_NS = 1_000_000_000L
        private const val CLOCKS_AGREE_NS = 2_000_000_000L
        private const val TIMESTAMP_SLACK_NS = 1_000_000L
        private val STRAIGHT = Curves().table()
    }
}
