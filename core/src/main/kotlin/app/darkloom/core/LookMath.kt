package app.darkloom.core

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The look computed on the CPU for standard (SDR) colour. It is the reference that every GPU path
 * is tested against, so it must stay in step with `shaders/look.glsl`.
 */
object LookMath {

    fun apply(argb: Int, u: LookUniforms): Int {
        val source = floatArrayOf(
            ((argb shr 16) and 0xFF) / 255f,
            ((argb shr 8) and 0xFF) / 255f,
            (argb and 0xFF) / 255f,
        )
        var r = toLinear(source[0]) * u.gainR
        var g = toLinear(source[1]) * u.gainG
        var b = toLinear(source[2]) * u.gainB

        val luma = Look.LUMA_R * r + Look.LUMA_G * g + Look.LUMA_B * b
        r = luma + (r - luma) * u.saturation
        g = luma + (g - luma) * u.saturation
        b = luma + (b - luma) * u.saturation

        val out = floatArrayOf(r, g, b)
        for (i in 0..2) {
            val encoded = toEncoded(out[i].coerceAtLeast(0f))
            val contrasted = ((encoded - 0.5f) * u.contrast + 0.5f).coerceIn(0f, 1f)
            out[i] = source[i] + (contrasted - source[i]) * u.strength
        }
        return (argb and 0xFF000000.toInt()) or
            ((out[0] * 255f).roundToInt() shl 16) or
            ((out[1] * 255f).roundToInt() shl 8) or
            (out[2] * 255f).roundToInt()
    }

    fun toLinear(v: Float): Float =
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

    fun toEncoded(v: Float): Float =
        if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f
}
