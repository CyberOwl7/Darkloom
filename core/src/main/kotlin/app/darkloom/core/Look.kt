package app.darkloom.core

import kotlinx.serialization.Serializable
import kotlin.math.pow

/**
 * One look: the settings a user picks, never pixels. Every slider runs from -1 to 1 with 0 as
 * neutral, except [exposure], which is in stops, and [strength], which runs from 0 to 1.
 *
 * Edits are saved with these names, so keep them, and give every new setting a neutral default.
 */
@Serializable
data class Look(
    val exposure: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val strength: Float = 1f,
) {
    /** The values the shader takes, worked out once per change rather than once per pixel. */
    fun uniforms(): LookUniforms {
        val red = 2f.pow(0.5f * temperature)
        val green = 2f.pow(-0.35f * tint)
        val blue = 2f.pow(-0.5f * temperature)
        // Keeps the brightness of a neutral grey unchanged when only the white balance moves.
        val luma = LUMA_R * red + LUMA_G * green + LUMA_B * blue
        val gain = 2f.pow(exposure) / luma
        return LookUniforms(
            gainR = red * gain,
            gainG = green * gain,
            gainB = blue * gain,
            contrast = 2f.pow(contrast),
            saturation = 1f + saturation,
            strength = strength.coerceIn(0f, 1f),
        )
    }

    companion object {
        const val LUMA_R = 0.2126f
        const val LUMA_G = 0.7152f
        const val LUMA_B = 0.0722f

        val NEUTRAL = Look()

        /** A strong look that moves every setting, used to compare the three render paths. */
        val TEST = Look(
            exposure = 0.4f,
            temperature = 0.35f,
            tint = -0.2f,
            contrast = 0.25f,
            saturation = 0.3f,
        )
    }
}

data class LookUniforms(
    val gainR: Float,
    val gainG: Float,
    val gainB: Float,
    val contrast: Float,
    val saturation: Float,
    val strength: Float,
)
