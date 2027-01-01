package app.darkloom.core

import kotlin.math.exp
import kotlin.math.pow

/**
 * Brings an HLG video back to normal brightness after Media3 has turned it into ordinary colour. Media3 keeps
 * room for highlights up to 500 nits, which leaves white paper at a quarter of full light. This raises white to
 * where people expect it and presses the highlights above it together instead of cutting them off.
 */
object HlgBrightness {
    /** HLG's reference white (signal 0.75), as linear light in Media3's result. */
    const val WHITE = 0.24f

    /** Takes and returns one encoded channel, from 0 to 1. */
    fun apply(encoded: Float): Float {
        val light = encoded.pow(GAMMA) / WHITE * GAIN
        val pressed = if (light <= KNEE) light else 1 - (1 - KNEE) * exp(-(light - KNEE) / (1 - KNEE))
        return pressed.pow(1 / GAMMA).coerceIn(0f, 1f)
    }

    /** Media3 encodes its tone mapped pictures with this plain curve, not with the sRGB one. */
    internal const val GAMMA = 2.2f

    private const val GAIN = 0.9f

    /** Light below this is only scaled, so skin and most of the picture keep their contrast. */
    private const val KNEE = 0.63f
}
