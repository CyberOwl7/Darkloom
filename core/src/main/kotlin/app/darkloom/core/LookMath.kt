package app.darkloom.core

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The look computed on the CPU for standard (SDR) colour. It is the reference that every GPU path
 * is tested against, so it must stay in step with `shaders/look.glsl`.
 */
object LookMath {

    fun apply(argb: Int, u: LookUniforms): Int {
        val colour = floatArrayOf(
            ((argb shr 16) and 0xFF) / 255f,
            ((argb shr 8) and 0xFF) / 255f,
            (argb and 0xFF) / 255f,
        )
        for (stage in u.stages) apply(colour, stage)
        return (argb and 0xFF000000.toInt()) or
            ((colour[0] * 255f).roundToInt() shl 16) or
            ((colour[1] * 255f).roundToInt() shl 8) or
            (colour[2] * 255f).roundToInt()
    }

    private fun apply(colour: FloatArray, s: LookStage) {
        val r = toLinear(colour[0]) * s.gainR
        val g = toLinear(colour[1]) * s.gainG
        val b = toLinear(colour[2]) * s.gainB

        val strongest = maxOf(r, g, b)
        val vividness = ((strongest - minOf(r, g, b)) / maxOf(strongest, 0.0001f)).coerceIn(0f, 1f)
        val saturation = s.saturation * (1f + s.vibrance * (1f - vividness))
        val luma = Look.LUMA_R * r + Look.LUMA_G * g + Look.LUMA_B * b

        val linear = floatArrayOf(r, g, b)
        for (i in 0..2) {
            val saturated = (luma + (linear[i] - luma) * saturation).coerceAtLeast(0f)
            val toned = tone(toEncoded(saturated), s)
            val curved = curve((toned - 0.5f) * s.contrast + 0.5f, s, channel = i)
            colour[i] += (curved - colour[i]) * s.strength
        }
    }

    private fun tone(v: Float, s: LookStage): Float {
        val t = v.coerceIn(0f, 1f)
        return v + t * (1f - t) * (s.shadows * (1f - t) + s.highlights * t)
    }

    private fun curve(v: Float, s: LookStage, channel: Int): Float {
        val at = v.coerceIn(0f, 1f) * (Curves.STEPS - 1)
        val low = minOf(at.toInt(), Curves.STEPS - 2)
        val a = s.curve[low * 3 + channel]
        val b = s.curve[(low + 1) * 3 + channel]
        return a + (b - a) * (at - low)
    }

    fun toLinear(v: Float): Float =
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

    fun toEncoded(v: Float): Float =
        if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f
}
