package app.darkloom.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** How the phone is held, and what to say about it. Plain Kotlin, so it is tested without a phone. */

/** A direction as the screen sees it: to its right, to its top and out of it towards the user. */
internal data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3) = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(by: Float) = Vec3(x * by, y * by, z * by)
    fun dot(other: Vec3) = x * other.x + y * other.y + z * other.z
    val length get() = sqrt(dot(this))

    /** The sensors describe the phone. This describes the screen after Android turned it by [rotation] quarters (Surface.ROTATION_*). */
    fun onScreen(rotation: Int) = when (rotation) {
        1 -> Vec3(-y, x, z)
        2 -> Vec3(-x, -y, z)
        3 -> Vec3(y, -x, z)
        else -> this
    }
}

/** Angles in degrees. */
internal data class Tilt(
    /** How far the phone is turned clockwise from upright, in whole quarters, from 0 to 3. */
    val quarter: Int,
    /** How much further clockwise than [quarter] it is turned. 0 is level. */
    val roll: Float,
    /** How far the screen looks up, so 0 is upright and 90 is lying on a table. */
    val lean: Float,
    /** For a phone that lies flat: how far its right and its top are too high. */
    val right: Float,
    val top: Float,
) {
    val isFlat get() = abs(lean) > FLAT

    companion object {
        /** Beyond this, turning the phone hardly changes what is level, so the horizon means nothing. */
        private const val FLAT = 65f

        /** [up] points away from the ground. Its length does not matter. */
        fun of(up: Vec3): Tilt {
            val length = up.length.coerceAtLeast(1e-6f)
            fun degrees(part: Float) = asin((part / length).coerceIn(-1f, 1f)).toDegrees()
            val turned = atan2(-up.x, up.y).toDegrees()
            val quarters = (turned / 90).roundToInt()
            return Tilt(Math.floorMod(quarters, 4), turned - quarters * 90, degrees(up.z), degrees(up.x), degrees(up.y))
        }
    }
}

internal fun Float.toDegrees() = this * 180 / PI.toFloat()

/** Tells trembling from a slow turn, which are both movement to the gyroscope. In radians a second. */
internal class Shake {
    private var turning = Vec3(0f, 0f, 0f)
    private var tremble = 0f
    private var lastNs = 0L

    /** The movement right now, without the slow turn. */
    var trembling = Vec3(0f, 0f, 0f)
        private set
    /** How fast the phone turns on purpose. */
    val turn get() = turning.length
    val jitter get() = sqrt(tremble)

    fun update(speed: Vec3, timeNs: Long) {
        val seconds = if (lastNs == 0L) 0f else ((timeNs - lastNs) / 1e9f).coerceIn(0f, 0.2f)
        lastNs = timeNs
        turning += (speed - turning) * (1 - exp(-seconds / 0.5f))
        val rest = speed - turning
        trembling = rest
        tremble += (rest.dot(rest) - tremble) * (1 - exp(-seconds / 0.4f))
    }

    fun reset() {
        turning = Vec3(0f, 0f, 0f)
        trembling = turning
        tremble = 0f
        lastNs = 0
    }
}

/** What the camera is doing, as far as holding the phone goes. */
internal enum class Holding { PHOTO, NIGHT, PORTRAIT, VIDEO }

internal enum class Advice(val text: String) {
    TURN_LEFT("Turn it a little to the left"),
    TURN_RIGHT("Turn it a little to the right"),
    UPRIGHT("Hold it upright, at eye level"),
    STEADY("Hold it steady, with both hands"),
    SLOWER("Move more slowly"),
}

/**
 * The one thing that would help most, or null if the phone is held well. Something [shown] already stays until it is
 * clearly better, so that it does not flicker. Angles beyond the limits are meant that way: nobody is told to
 * straighten a photo of the sky.
 */
internal fun adviceFor(holding: Holding, tilt: Tilt, turn: Float, jitter: Float, shown: Advice?): Advice? {
    fun limit(advice: Advice, value: Float) = if (shown == advice) value * 0.5f else value
    val isCrooked = !tilt.isFlat && abs(tilt.lean) < 45 && abs(tilt.roll) < 20
    return when (holding) {
        // The level line says the rest.
        Holding.PHOTO -> null
        Holding.NIGHT -> Advice.STEADY.takeIf { jitter > limit(it, 0.07f) }
        // From above or below, a face looks out of proportion. A child on the floor is meant to be seen from above.
        Holding.PORTRAIT -> Advice.UPRIGHT.takeIf { abs(tilt.lean) in limit(it, 12f)..40f }
        Holding.VIDEO -> when {
            jitter > limit(Advice.STEADY, 0.35f) -> Advice.STEADY
            turn > limit(Advice.SLOWER, 0.7f) -> Advice.SLOWER
            isCrooked && tilt.roll > limit(Advice.TURN_LEFT, 4f) -> Advice.TURN_LEFT
            isCrooked && -tilt.roll > limit(Advice.TURN_RIGHT, 4f) -> Advice.TURN_RIGHT
            else -> null
        }
    }
}

/** Decides when to speak up. Waits a moment first, says when it is right, and gives up on someone who wants it otherwise. */
internal class Patience {
    data class Shown(val advice: Advice, val isDone: Boolean)

    private var shown: Advice? = null
    private var shownMs = 0L
    private var wanted: Advice? = null
    private var wantedMs = 0L
    private var goodMs: Long? = null
    private var doneMs: Long? = null
    private val ignored = mutableSetOf<Advice>()

    val current get() = shown

    fun reset() {
        shown = null
        wanted = null
        goodMs = null
        doneMs = null
        ignored.clear()
    }

    fun update(advice: Advice?, nowMs: Long): Shown? {
        val now = shown
        val done = doneMs
        when {
            now == null -> {
                val next = advice?.takeIf { it !in ignored }
                if (next != wanted) {
                    wanted = next
                    wantedMs = nowMs
                }
                if (next != null && nowMs - wantedMs >= BEFORE_MS) {
                    shown = next
                    shownMs = nowMs
                }
            }
            done != null -> if (nowMs - done >= DONE_MS) hide()
            advice == now -> {
                goodMs = null
                if (nowMs - shownMs >= LONGEST_MS) {
                    ignored += now
                    hide()
                }
            }
            else -> {
                val since = goodMs ?: nowMs.also { goodMs = it }
                if (nowMs - since >= GOOD_MS) if (advice == null) doneMs = nowMs else hide()
            }
        }
        return shown?.let { Shown(it, doneMs != null) }
    }

    private fun hide() {
        shown = null
        wanted = null
        goodMs = null
        doneMs = null
    }

    companion object {
        const val BEFORE_MS = 700L
        const val GOOD_MS = 300L
        const val DONE_MS = 900L
        const val LONGEST_MS = 6_000L
    }
}

/** Whether something is level, with a gap between yes and no so that it does not flicker at the edge. */
internal fun isLevel(degrees: Float, was: Boolean) = abs(degrees) < if (was) 1.2f else 0.6f

/** For a phone that lies flat. */
internal val Tilt.fromFlat get() = hypot(right, top)
