package app.darkloom.camera

import kotlin.math.exp

/** How long a night photo takes: first the phone must be held still, then it works on the photo by itself. */
internal data class NightTimes(val holdMs: Long = 2_000, val workMs: Long = 2_000) {
    /** Where on the ring holding still ends. */
    val holdShare get() = holdMs / (holdMs + workMs).coerceAtLeast(1).toFloat()

    /** Leans towards what the last photo took, because every phone differs and the first photo is slower than the rest. */
    fun learn(heldMs: Long, workedMs: Long) = NightTimes(mix(holdMs, heldMs), mix(workMs, workedMs))

    private fun mix(old: Long, new: Long) = ((old + new) / 2).coerceIn(0, 20_000)
}

/** A wait that the ring around the shutter button shows. Android does not say how long it will be, so it is a guess. */
internal class ShutterWait(val times: NightTimes, private val startMs: Long) {
    private var moveMs: Long? = null
    private var atMove = 0f

    /** The phone has all it needs and may move. Only the first call counts. */
    fun mayMove(nowMs: Long) {
        if (moveMs != null) return
        atMove = part(nowMs)
        moveMs = nowMs
    }

    /** From 0 to just below 1. It never goes back and never stands still, but slows down when the guess was too short. */
    fun part(nowMs: Long): Float {
        val moved = moveMs ?: return times.holdShare * ease(nowMs - startMs, times.holdMs)
        return (atMove + (1 - atMove) * ease(nowMs - moved, times.workMs)).coerceAtMost(0.995f)
    }

    /** What to expect next time. */
    fun learn(endMs: Long): NightTimes {
        val moved = moveMs ?: endMs
        return times.learn(moved - startMs, endMs - moved)
    }

    private fun ease(passedMs: Long, expectedMs: Long): Float {
        val x = passedMs.coerceAtLeast(0) / expectedMs.coerceAtLeast(1).toFloat()
        return if (x < STEADY) x else 1 - (1 - STEADY) * exp(-(x - STEADY) / (1 - STEADY))
    }

    private companion object {
        const val STEADY = 0.8f
    }
}
