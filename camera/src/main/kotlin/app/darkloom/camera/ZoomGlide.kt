package app.darkloom.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow

/**
 * Moves the zoom like a weight on a damped spring: it starts and stops gently, never overshoots, and a
 * new target bends the movement instead of restarting it. A lens takes over while the picture is
 * moving, which hides most of the change. Works in doublings, so every part of the way looks equally fast.
 */
internal class ZoomGlide(ratio: Float) {
    private var place = log2(ratio)
    /** In doublings a second. */
    var speed = 0f
        private set

    val ratio get() = 2f.pow(place)

    /** [pace] is how eager the spring is, per second. Returns whether there is still way to go. */
    fun move(target: Float, pace: Float, seconds: Float): Boolean {
        val goal = log2(target)
        val away = place - goal
        val push = speed + pace * away
        val fade = exp(-pace * seconds)
        place = goal + (away + push * seconds) * fade
        speed = (speed - pace * push * seconds) * fade
        if (abs(place - goal) > 0.002f || abs(speed) > 0.02f) return true
        place = goal
        speed = 0f
        return false
    }

    companion object {
        /** A button's zoom takes about 0.8 s, or 2 s in a recording, where the move itself is part of the video. */
        const val BUTTON = 9f
        const val BUTTON_RECORDING = 3.5f

        /** Fingers are followed closely. A recording smooths out more of their shaking. */
        const val PINCH = 40f
        const val PINCH_RECORDING = 12f
    }
}
