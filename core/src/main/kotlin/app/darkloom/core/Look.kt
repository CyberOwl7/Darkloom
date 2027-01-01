package app.darkloom.core

import kotlinx.serialization.Serializable
import kotlin.math.pow

/**
 * One look: the settings a user picks, never pixels. Every slider runs from -1 to 1 with 0 as
 * neutral, except [exposure], which is in stops, and [strength], which runs from 0 to 1.
 * Looks are saved as JSON, so every setting needs a default for files written before it existed.
 */
@Serializable
data class Look(
    val exposure: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val strength: Float = 1f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val vibrance: Float = 0f,
    val curves: Curves = Curves(),
    /** A filter applied first, with its own [strength]. A filter cannot hold another filter. */
    val filter: Look? = null,
) {
    /** The values the shader takes, worked out once per change rather than once per pixel. */
    fun uniforms(): LookUniforms =
        LookUniforms(listOfNotNull(filter?.copy(filter = null)?.stage(), stage()))

    private fun stage(): LookStage {
        val red = 2f.pow(0.5f * temperature)
        val green = 2f.pow(-0.35f * tint)
        val blue = 2f.pow(-0.5f * temperature)
        // Keeps the brightness of a neutral grey unchanged when only the white balance moves.
        val luma = LUMA_R * red + LUMA_G * green + LUMA_B * blue
        val gain = 2f.pow(exposure) / luma
        return LookStage(
            gainR = red * gain,
            gainG = green * gain,
            gainB = blue * gain,
            contrast = 2f.pow(contrast),
            saturation = 1f + saturation,
            strength = strength.coerceIn(0f, 1f),
            highlights = TONE_REACH * highlights,
            shadows = TONE_REACH * shadows,
            vibrance = vibrance,
            curve = curves.table(),
        )
    }

    companion object {
        const val LUMA_R = 0.2126f
        const val LUMA_G = 0.7152f
        const val LUMA_B = 0.0722f

        /** Below 1, so that no slider position can turn a brighter tone into a darker one. */
        private const val TONE_REACH = 0.9f

        val NEUTRAL = Look()

        /** A strong look that moves every setting, used to compare the three render paths. */
        val TEST = Look(
            exposure = 0.4f,
            temperature = 0.35f,
            tint = -0.2f,
            contrast = 0.25f,
            saturation = 0.3f,
            highlights = -0.5f,
            shadows = 0.4f,
            vibrance = 0.3f,
            curves = Curves(
                all = Curve.of(0f to 0.05f, 0.3f to 0.25f, 0.7f to 0.78f, 1f to 1f),
                red = Curve.of(0f to 0f, 0.5f to 0.55f, 1f to 1f),
                green = Curve.of(0f to 0f, 0.4f to 0.37f, 1f to 0.97f),
                blue = Curve.of(0f to 0.08f, 1f to 0.92f),
            ),
            filter = Look(exposure = -0.2f, contrast = 0.2f, saturation = -0.5f, strength = 0.6f),
        )
    }
}

/** One pass of the look over a pixel, in the units the shader uses. */
class LookStage(
    val gainR: Float,
    val gainG: Float,
    val gainB: Float,
    val contrast: Float,
    val saturation: Float,
    val strength: Float,
    val highlights: Float,
    val shadows: Float,
    val vibrance: Float,
    /** Red, green and blue out for each of [Curves.STEPS] evenly spaced inputs. */
    val curve: FloatArray,
) {
    fun withGain(gain: FloatArray) = LookStage(
        gainR * gain[0], gainG * gain[1], gainB * gain[2],
        contrast, saturation, strength, highlights, shadows, vibrance, curve,
    )
}

/** The filter, if there is one, and then the user's own settings. Never more than [MAX_STAGES]. */
class LookUniforms(val stages: List<LookStage>) {
    /** 0 when the look leaves only greys, 1 when it keeps the photo's colours or strengthens them. */
    val colourKept: Float
        get() = stages.fold(1f) { kept, s -> kept * (1f + (s.saturation - 1f) * s.strength).coerceIn(0f, 1f) }

    /** The same look over a picture whose light is first multiplied by [gain]: red, green and blue. */
    fun withGain(gain: FloatArray) = LookUniforms(stages.mapIndexed { i, s -> if (i == 0) s.withGain(gain) else s })

    companion object {
        const val MAX_STAGES = 2
    }
}

/** A filter that comes with the app, or a look the user saved under a name. */
@Serializable
data class NamedLook(val name: String, val look: Look)
