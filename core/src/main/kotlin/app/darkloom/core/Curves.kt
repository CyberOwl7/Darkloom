package app.darkloom.core

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.sign

@Serializable
data class CurvePoint(val x: Float, val y: Float)

/**
 * A tone curve through [points], which run left to right between 0 and 1. It never overshoots:
 * between two points it stays between their heights.
 */
@Serializable
data class Curve(val points: List<CurvePoint> = STRAIGHT) {

    val isStraight get() = points == STRAIGHT

    fun at(x: Float): Float {
        val next = points.indexOfFirst { it.x >= x }
        if (next == 0) return points.first().y
        if (next < 0) return points.last().y
        val a = points[next - 1]
        val b = points[next]
        val width = b.x - a.x
        val t = (x - a.x) / width
        val u = 1 - t
        // A cubic through both points with a chosen slope at each.
        return a.y * u * u * (1 + 2 * t) + b.y * t * t * (3 - 2 * t) +
            width * t * u * (slope(next - 1) * u - slope(next) * t)
    }

    /** The Fritsch-Butland slope, which is flat at a peak and so cannot overshoot. */
    private fun slope(i: Int): Float {
        if (i == 0) return steepness(0)
        if (i == points.lastIndex) return steepness(i - 1)
        val before = steepness(i - 1)
        val after = steepness(i)
        if (before.sign != after.sign || before == 0f) return 0f
        val smaller = minOf(abs(before), abs(after))
        val larger = maxOf(abs(before), abs(after))
        return before.sign * 3 * smaller * larger / (larger + 2 * smaller)
    }

    private fun steepness(i: Int) = (points[i + 1].y - points[i].y) / (points[i + 1].x - points[i].x)

    /** Adds a point and returns the new curve with its index, or null if there is no room for it. */
    fun add(x: Float, y: Float): Pair<Curve, Int>? {
        if (points.size >= MAX_POINTS) return null
        if (points.any { abs(it.x - x) < MIN_GAP } || x !in points.first().x..points.last().x) return null
        val index = points.count { it.x < x }
        val added = points.toMutableList().apply { add(index, CurvePoint(x, y.coerceIn(0f, 1f))) }
        return Curve(added) to index
    }

    /** Moves a point, keeping it between its neighbours. The two ends only move up and down. */
    fun move(index: Int, x: Float, y: Float): Curve {
        val old = points[index]
        val newX = if (index == 0 || index == points.lastIndex) {
            old.x
        } else {
            x.coerceIn(points[index - 1].x + MIN_GAP, points[index + 1].x - MIN_GAP)
        }
        return Curve(points.toMutableList().apply { set(index, CurvePoint(newX, y.coerceIn(0f, 1f))) })
    }

    /** Removes a point, except the two ends. */
    fun remove(index: Int): Curve =
        if (index == 0 || index == points.lastIndex) this else Curve(points.filterIndexed { i, _ -> i != index })

    companion object {
        val STRAIGHT = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))
        const val MAX_POINTS = 10
        const val MIN_GAP = 0.03f

        fun of(vararg points: Pair<Float, Float>) = Curve(points.map { CurvePoint(it.first, it.second) })
    }
}

/** [all] moves the three colours together, then each colour has a curve of its own. */
@Serializable
data class Curves(
    val all: Curve = Curve(),
    val red: Curve = Curve(),
    val green: Curve = Curve(),
    val blue: Curve = Curve(),
) {
    /** Samples the curves for the shader, which draws straight lines between the samples. */
    fun table(): FloatArray {
        val table = FloatArray(STEPS * 3)
        for (i in 0 until STEPS) {
            val shared = all.at(i / (STEPS - 1f))
            table[i * 3] = red.at(shared)
            table[i * 3 + 1] = green.at(shared)
            table[i * 3 + 2] = blue.at(shared)
        }
        return table
    }

    companion object {
        /** `look.glsl` has the same number. */
        const val STEPS = 33
    }
}
