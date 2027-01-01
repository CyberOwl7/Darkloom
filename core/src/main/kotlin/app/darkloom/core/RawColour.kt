package app.darkloom.core

import kotlin.math.abs
import kotlin.math.hypot

/**
 * The colour of a light. [tint] is 0 for light from glowing things, such as a candle or the sun, above 0 for
 * greener light and below for pinker. A photo corrected for greener light turns pinker, as in other editors.
 */
data class WhitePoint(val kelvin: Double, val tint: Double)

/** Turns a camera's own red, green and blue into the screen's, for any light. */
class RawColour(private val lights: List<Light>, private val asShotNeutral: DoubleArray) {
    /** What the camera's maker measured under one light. [toCamera] starts from XYZ and [forward] leads to it. */
    class Light(val kelvin: Double, val toCamera: DoubleArray, val forward: DoubleArray?, val calibration: DoubleArray)

    /** The light the camera believed it saw. */
    val asShot: WhitePoint = run {
        var (x, y) = 0.3457 to 0.3585
        // The matrix depends on the light and the light on the matrix, so go round until they agree.
        repeat(30) {
            val xyz = between(whitePoint(x, y).kelvin) { it.toCamera }.inverse().times3(asShotNeutral)
            val sum = xyz.sum()
            x = (x + xyz[0] / sum) / 2
            y = (y + xyz[1] / sum) / 2
        }
        whitePoint(x, y)
    }

    /** What the camera measures on a grey thing in this light, with its strongest colour at 1. */
    fun neutral(light: WhitePoint?): DoubleArray {
        val neutral = if (light == null) asShotNeutral else {
            between(light.kelvin) { it.toCamera }.times3(light.toXyz()).map { it.coerceAtLeast(0.01) }.toDoubleArray()
        }
        val largest = neutral.max()
        return DoubleArray(3) { neutral[it] / largest }
    }

    /** From camera colours divided by [neutral] to linear sRGB. Keeps grey grey. */
    fun toScreen(light: WhitePoint?): DoubleArray {
        val now = light ?: asShot
        val neutral = neutral(light)
        val forward = if (lights.all { it.forward != null }) between(now.kelvin) { it.forward!! } else null
        val toXyz = if (forward != null) {
            val camera = between(now.kelvin) { it.calibration }.inverse()
            val reference = camera.times3(neutral)
            forward * diagonal(DoubleArray(3) { 1 / reference[it] }) * camera * diagonal(neutral)
        } else {
            adaptToD50(now.toXyz()) * between(now.kelvin) { it.toCamera }.inverse() * diagonal(neutral)
        }
        val matrix = D50_TO_SRGB * toXyz
        // Rounded numbers in the file leave grey slightly coloured.
        return DoubleArray(9) { i -> matrix[i] / (0..2).sumOf { matrix[i / 3 * 3 + it] } }
    }

    private fun between(kelvin: Double, pick: (Light) -> DoubleArray): DoubleArray {
        val low = lights.first()
        val high = lights.last()
        if (low.kelvin == high.kelvin) return pick(low)
        val part = ((1 / kelvin - 1 / high.kelvin) / (1 / low.kelvin - 1 / high.kelvin)).coerceIn(0.0, 1.0)
        val (a, b) = pick(low) to pick(high)
        return DoubleArray(9) { a[it] * part + b[it] * (1 - part) }
    }
}

private const val TINT_SCALE = 3000.0

/** Krystek's fit of the colours of glowing bodies, in the 1960 colour plane where distance means something. */
private fun glow(kelvin: Double): Pair<Double, Double> {
    val t = kelvin
    return (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t * t) / (1 + 8.42420235e-4 * t + 7.08145163e-7 * t * t) to
        (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t * t) / (1 - 2.89741816e-5 * t + 1.61456053e-7 * t * t)
}

/** A step of length 1 away from the line of glowing bodies, towards green. */
private fun across(kelvin: Double): Pair<Double, Double> {
    val (u1, v1) = glow(kelvin * 0.99)
    val (u2, v2) = glow(kelvin * 1.01)
    val length = hypot(u2 - u1, v2 - v1)
    return (v2 - v1) / length to -(u2 - u1) / length
}

internal fun whitePoint(x: Double, y: Double): WhitePoint {
    val u = 4 * x / (-2 * x + 12 * y + 3)
    val v = 6 * y / (-2 * x + 12 * y + 3)
    // Even steps in one part per million over kelvin look even to the eye.
    var low = 1e6 / 15000
    var high = 1e6 / 1700
    fun distance(mired: Double) = glow(1e6 / mired).let { hypot(u - it.first, v - it.second) }
    repeat(60) {
        val a = low + (high - low) / 3
        val b = high - (high - low) / 3
        if (distance(a) < distance(b)) high = b else low = a
    }
    val kelvin = 2e6 / (low + high)
    val (u0, v0) = glow(kelvin)
    val (du, dv) = across(kelvin)
    return WhitePoint(kelvin, ((u - u0) * du + (v - v0) * dv) * TINT_SCALE)
}

internal fun WhitePoint.toXyz(): DoubleArray {
    val (u0, v0) = glow(kelvin)
    val (du, dv) = across(kelvin)
    val u = u0 + du * tint / TINT_SCALE
    val v = v0 + dv * tint / TINT_SCALE
    val x = 3 * u / (2 * u - 8 * v + 4)
    val y = 2 * v / (2 * u - 8 * v + 4)
    return doubleArrayOf(x / y, 1.0, (1 - x - y) / y)
}

// 3 by 3 matrices, row by row.

internal val IDENTITY = diagonal(doubleArrayOf(1.0, 1.0, 1.0))
private val D50 = doubleArrayOf(0.96422, 1.0, 0.82521)
private val D50_TO_SRGB = doubleArrayOf(
    3.1338561, -1.6168667, -0.4906146,
    -0.9787684, 1.9161415, 0.0334540,
    0.0719453, -0.2289914, 1.4052427,
)
private val BRADFORD = doubleArrayOf(0.8951, 0.2664, -0.1614, -0.7502, 1.7135, 0.0367, 0.0389, -0.0685, 1.0296)

private fun adaptToD50(white: DoubleArray): DoubleArray {
    val from = BRADFORD.times3(white)
    val to = BRADFORD.times3(D50)
    return BRADFORD.inverse() * diagonal(DoubleArray(3) { to[it] / from[it] }) * BRADFORD
}

internal fun diagonal(v: DoubleArray) = doubleArrayOf(v[0], 0.0, 0.0, 0.0, v[1], 0.0, 0.0, 0.0, v[2])

internal operator fun DoubleArray.times(o: DoubleArray) =
    DoubleArray(9) { i -> (0..2).sumOf { this[i / 3 * 3 + it] * o[it * 3 + i % 3] } }

internal fun DoubleArray.times3(v: DoubleArray) = DoubleArray(3) { r -> (0..2).sumOf { this[r * 3 + it] * v[it] } }

internal fun DoubleArray.inverse(): DoubleArray {
    val m = this
    fun minor(a: Int, b: Int, c: Int, d: Int) = m[a] * m[d] - m[b] * m[c]
    val determinant = m[0] * minor(4, 5, 7, 8) - m[1] * minor(3, 5, 6, 8) + m[2] * minor(3, 4, 6, 7)
    require(abs(determinant) > 1e-12)
    return doubleArrayOf(
        minor(4, 5, 7, 8), minor(2, 1, 8, 7), minor(1, 2, 4, 5),
        minor(5, 3, 8, 6), minor(0, 2, 6, 8), minor(2, 0, 5, 3),
        minor(3, 4, 6, 7), minor(1, 0, 7, 6), minor(0, 1, 3, 4),
    ).also { for (i in it.indices) it[i] /= determinant }
}
