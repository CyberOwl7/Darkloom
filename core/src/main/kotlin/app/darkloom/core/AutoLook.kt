package app.darkloom.core

import kotlin.math.log2
import kotlin.math.pow

/** What a picture is like, measured from a small copy of it. Tones run from 0 to 1, sRGB-encoded. */
data class Scene(
    /**
     * The tones that 1%, half and 99% of the picture are darker than. [middle] averages the tones around the half,
     * because a picture that is half dark and half bright would otherwise jump between the two.
     */
    val darkest: Float,
    val middle: Float,
    val brightest: Float,
    /** How much of the picture is in deep shadow, and how much is close to white. */
    val shadowShare: Float,
    val highlightShare: Float,
    /** 0 for a grey picture, 1 for one made of pure colours. */
    val colourfulness: Float,
    /** How much stronger red is than blue in pale, bright things: about 0.2 under a warm lamp, below 0 in blue light. */
    val warmth: Float = 0f,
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
            val around = tones.size / 4..(tones.size - 1) * 3 / 4
            val middle = around.sumOf { tones[it].toDouble() }.toFloat() / around.count()
            return Scene(
                darkest = toneAt(0.01f),
                middle = middle,
                brightest = toneAt(0.99f),
                shadowShare = tones.count { it < 0.25f } / tones.size.toFloat(),
                highlightShare = tones.count { it > 0.85f } / tones.size.toFloat(),
                colourfulness = colour / tones.size,
                warmth = warmth(pixels, middle),
            )
        }

        /** Strongly coloured things say nothing about the light, so only pale ones count. */
        private fun warmth(pixels: IntArray, middle: Float): Float {
            var count = 0
            var sum = 0f
            for (argb in pixels) {
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF
                val strongest = maxOf(r, g, b)
                if ((Look.LUMA_R * r + Look.LUMA_G * g + Look.LUMA_B * b) / 255f < middle) continue
                if (strongest == 0 || strongest - minOf(r, g, b) > 0.35f * strongest) continue
                count++
                sum += (r - b) / strongest.toFloat()
            }
            return if (count < pixels.size * 0.05f) 0f else sum / count
        }
    }
}

/**
 * Chooses a flattering look for one scene: open shadows, calm highlights, clear contrast and richer
 * colour where colour is weak. It stays gentle, and leaves night scenes dark and grey things grey.
 */
object AutoLook {
    /**
     * Set [keepExposure] or [keepWhite] when the user chose that by hand, so it is not undone. [iso] is the
     * camera's sensitivity: the higher it is, the more noise brightening would show.
     */
    fun of(
        scene: Scene, keepExposure: Boolean = false, keepWhite: Boolean = false, iso: Int? = null,
        tuning: CameraTuning = CameraTuning.GENERAL,
    ): Look {
        // A mostly black picture is a night scene or a silhouette. Lifting it shows only noise.
        val daylight = ramp(0.04f, 0.2f, scene.middle)
        // Snow and paper are meant to be bright. Calming them would turn them grey.
        val notBright = 1f - ramp(0.5f, 0.7f, scene.middle)
        val hasColour = ramp(0.02f, 0.08f, scene.colourfulness)
        // Lamplight is warm enough already. Richer colour would turn its whites yellow.
        val warm = ramp(0.05f, 0.2f, scene.warmth)
        val grain = if (iso == null) 0f else ramp(0f, 2.5f, log2(iso / 150f))

        val wanted = PULL * stops(from = scene.middle, to = tuning.enhancedMiddle)
        val flatness = (0.75f - (scene.brightest - scene.darkest)).coerceAtLeast(0f)
        val contrast = 0.08f + (0.7f * flatness).coerceAtMost(0.27f)
        // How far the curve moves the dark and bright quarters apart.
        val bend = (2f.pow(contrast) - 1) / 4
        // It moves bright tones up, so leave room for that below white.
        val highest = 0.97f - 0.6f * bend
        val roomAbove = stops(from = scene.brightest, to = highest).coerceAtLeast(0f)
        val exposure = if (keepExposure) 0f else wanted.coerceIn(-0.1f * notBright, minOf(0.5f, roomAbove)) * daylight * (1 - 0.5f * grain)
        return Look(
            exposure = exposure,
            temperature = if (keepWhite) 0f else 0.04f * hasColour * (1 - 2 * warm) + tuning.enhancedTemperature,
            tint = if (keepWhite) 0f else tuning.enhancedTint,
            highlights = 0f - (0.8f * scene.highlightShare).coerceAtMost(0.4f) * notBright,
            shadows = (0.1f + 0.6f * scene.shadowShare).coerceAtMost(0.4f) * daylight * (1 - 0.7f * grain),
            vibrance = (0.35f - 0.6f * scene.colourfulness).coerceIn(0.08f, 0.3f) * hasColour * daylight * (1 - 0.6f * warm) * tuning.enhancedColour,
            // A curve rather than the contrast setting, which would turn the darkest shadows pure black.
            curves = Curves(all = Curve.of(0f to 0f, 0.25f to 0.25f - bend, 0.75f to 0.75f + bend, 1f to 1f)),
        )
    }

    /** Moves part of the way from one automatic look to the next, so the live picture never jumps. */
    fun blend(from: Look, to: Look, amount: Float): Look {
        fun mix(a: Float, b: Float) = a + (b - a) * amount
        return Look(
            exposure = mix(from.exposure, to.exposure),
            temperature = mix(from.temperature, to.temperature),
            tint = mix(from.tint, to.tint),
            highlights = mix(from.highlights, to.highlights),
            shadows = mix(from.shadows, to.shadows),
            vibrance = mix(from.vibrance, to.vibrance),
            curves = Curves(all = mix(from.curves.all, to.curves.all, amount)),
        )
    }

    private fun mix(from: Curve, to: Curve, amount: Float): Curve {
        if (from.points.size != to.points.size) return to
        return Curve(from.points.zip(to.points) { a, b -> CurvePoint(a.x, a.y + (b.y - a.y) * amount) })
    }

    /** How much of the way to the ideal brightness to go. The camera's own exposure is mostly right. */
    private const val PULL = 0.4f
}

/**
 * Brightens a plain picture the way turning up the light would: every tone by the same amount. Phones often
 * expose low to protect highlights and count on their own tone curve to make up for it, so a picture with a
 * standard curve comes out dark.
 */
object PlainLight {
    /**
     * The next brightening in stops, given the [current] one and a [scene] that already has it. [asked] is how
     * many stops brighter the user set the camera, which must not be undone.
     */
    fun next(scene: Scene, current: Float, asked: Float = 0f, tuning: CameraTuning = CameraTuning.GENERAL): Float {
        if (scene.brightest >= 0.985f) {
            // Too bright to measure, so step down, unless the user wanted it this bright.
            return if (asked > 0f) current else (current - 0.5f).coerceAtLeast(0f)
        }
        val middle = stops(from = scene.middle, to = tuning.naturalMiddle) + current + asked
        val brightest = stops(from = scene.brightest, to = BRIGHTEST) + current + asked
        // A mostly black picture is meant to be dark.
        val night = 1 - ramp(4.5f, 6.5f, middle)
        return minOf(middle, brightest).coerceIn(0f, MOST) * night
    }

    /** Bright things stay clearly below white, because one colour can reach its limit before the others. */
    private const val BRIGHTEST = 0.92f
    private const val MOST = 2f
}

/** How much more light a night photo needs than the camera's own exposure gave it, which has a limit in the dark. */
object NightLight {
    /**
     * In stops, below 0 if there is too much already. [asked] is how many stops brighter the user set the camera,
     * which [scene] has as far as the camera could do it.
     */
    fun stops(scene: Scene, asked: Float, tuning: CameraTuning): Float =
        asked + minOf(stops(scene.middle, tuning.nightMiddle), stops(scene.brightest, tuning.nightBrightest))
}

private fun stops(from: Float, to: Float) =
    log2(LookMath.toLinear(to) / LookMath.toLinear(from).coerceAtLeast(0.001f))

internal fun ramp(low: Float, high: Float, v: Float): Float {
    val t = ((v - low) / (high - low)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}
