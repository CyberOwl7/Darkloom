package app.darkloom.core

import kotlin.math.log2
import kotlin.math.pow

/** What a picture is like, measured from a small copy of it. Tones run from 0 to 1, sRGB-encoded. */
data class Scene(
    /** The tones that 1%, half and 99% of the picture are darker than. */
    val darkest: Float,
    val middle: Float,
    val brightest: Float,
    /** How much of the picture is in deep shadow, and how much is close to white. */
    val shadowShare: Float,
    val highlightShare: Float,
    /** 0 for a grey picture, 1 for one made of pure colours. */
    val colourfulness: Float,
) {
    companion object {
        fun of(pixels: IntArray): Scene {
            require(pixels.isNotEmpty())
            val tones = FloatArray(pixels.size)
            var colour = 0f
            pixels.forEachIndexed { i, argb ->
                val r = ((argb shr 16) and 0xFF) / 255f
                val g = ((argb shr 8) and 0xFF) / 255f
                val b = (argb and 0xFF) / 255f
                tones[i] = Look.LUMA_R * r + Look.LUMA_G * g + Look.LUMA_B * b
                colour += maxOf(r, g, b) - minOf(r, g, b)
            }
            tones.sort()
            fun toneAt(share: Float) = tones[(share * (tones.size - 1)).toInt()]
            return Scene(
                darkest = toneAt(0.01f),
                middle = toneAt(0.5f),
                brightest = toneAt(0.99f),
                shadowShare = tones.count { it < 0.25f } / tones.size.toFloat(),
                highlightShare = tones.count { it > 0.85f } / tones.size.toFloat(),
                colourfulness = colour / tones.size,
            )
        }
    }
}

/**
 * Chooses a flattering look for one scene: open shadows, calm highlights, clear contrast and richer
 * colour where colour is weak. It stays gentle, and leaves night scenes dark and grey things grey.
 */
object AutoLook {
    /** Set [keepExposure] or [keepWhite] when the user chose that by hand, so it is not undone. */
    fun of(scene: Scene, keepExposure: Boolean = false, keepWhite: Boolean = false): Look {
        // A mostly black picture is a night scene or a silhouette. Lifting it shows only noise.
        val daylight = ramp(0.04f, 0.2f, scene.middle)
        // Snow and paper are meant to be bright. Calming them would turn them grey.
        val notBright = 1f - ramp(0.5f, 0.7f, scene.middle)
        val hasColour = ramp(0.02f, 0.08f, scene.colourfulness)

        val wanted = PULL * stops(from = scene.middle, to = IDEAL_MIDDLE)
        val flatness = (0.75f - (scene.brightest - scene.darkest)).coerceAtLeast(0f)
        val contrast = 0.08f + (0.7f * flatness).coerceAtMost(0.27f)
        // Contrast moves bright tones up as well, so leave room for that below white.
        val highest = 0.5f + 0.47f / 2f.pow(contrast)
        val roomAbove = stops(from = scene.brightest, to = highest).coerceAtLeast(0f)
        val exposure = if (keepExposure) 0f else wanted.coerceIn(-0.1f * notBright, minOf(0.5f, roomAbove)) * daylight
        return Look(
            exposure = exposure,
            temperature = if (keepWhite) 0f else 0.04f * hasColour,
            contrast = contrast,
            highlights = 0f - (0.8f * scene.highlightShare).coerceAtMost(0.4f) * notBright,
            shadows = (0.1f + 0.6f * scene.shadowShare).coerceAtMost(0.4f) * daylight,
            vibrance = (0.35f - 0.6f * scene.colourfulness).coerceIn(0.08f, 0.3f) * hasColour * daylight,
        )
    }

    /** Moves part of the way from one automatic look to the next, so the live picture never jumps. */
    fun blend(from: Look, to: Look, amount: Float): Look {
        fun mix(a: Float, b: Float) = a + (b - a) * amount
        return Look(
            exposure = mix(from.exposure, to.exposure),
            temperature = mix(from.temperature, to.temperature),
            contrast = mix(from.contrast, to.contrast),
            highlights = mix(from.highlights, to.highlights),
            shadows = mix(from.shadows, to.shadows),
            vibrance = mix(from.vibrance, to.vibrance),
        )
    }

    private const val IDEAL_MIDDLE = 0.46f

    /** How much of the way to the ideal brightness to go. The camera's own exposure is mostly right. */
    private const val PULL = 0.4f

    private fun stops(from: Float, to: Float) =
        log2(LookMath.toLinear(to) / LookMath.toLinear(from).coerceAtLeast(0.001f))

    private fun ramp(low: Float, high: Float, v: Float): Float {
        val t = ((v - low) / (high - low)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
}
