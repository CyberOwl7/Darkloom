package app.darkloom.camera

import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * How to take a dark scene by hand: [pictures] in a row, each with the same [exposure]. [boost] is how much the camera
 * brightens each picture after the sensor, in percent, for what ISO alone cannot reach.
 */
internal data class BurstPlan(val exposure: ManualSettings.Exposure, val boost: Int, val pictures: Int) {
    /** What the ISO would be if it did all the work. */
    val fullIso get() = (exposure.iso * (boost / 100f)).roundToInt()

    companion object {
        /** A hand holds the phone steady about this long at 1x. */
        private const val LONGEST_NS = 1_000_000_000L / 6
        /** All pictures together. Longer gives less grain, and more people who move. */
        private const val TOTAL_NS = 1_330_000_000L
        /** When it is so dark that grain is worse than a little shake. */
        private const val LONGEST_DARK_NS = 1_000_000_000L / 4
        private const val TOTAL_DARK_NS = 1_750_000_000L
        private const val DARK_STOPS = 2f
        private const val FEWEST = 6
        /** Each picture that waits to be merged takes about 19 MB. */
        private const val MOST = 10

        /**
         * [light] is ISO times seconds, and [stops] how many more stops than that it needs. [boosts] is what the camera
         * can add after the sensor, in percent. Returns null if the exposure cannot be set by hand. A camera that
         * reaches its limits gives a darker picture, which is made up for after merging.
         */
        fun of(light: Float, stops: Float, zoom: Float, limits: ManualLimits, boosts: IntRange = 100..100): BurstPlan? {
            val isos = limits.iso ?: return null
            val shutters = limits.shutterNs ?: return null
            val isVeryDark = stops >= DARK_STOPS
            val wanted = light * 2f.pow(stops)
            // Zooming in enlarges the shaking too.
            val steady = ((if (isVeryDark) LONGEST_DARK_NS else LONGEST_NS) / maxOf(zoom, 1f).toDouble()).toLong()
            val atLowestIso = (wanted / isos.first * 1e9).toLong()
            val shutter = minOf(steady, atLowestIso).coerceIn(shutters)
            val fullIso = wanted / (shutter / 1e9)
            val iso = fullIso.roundToInt().coerceIn(isos)
            val boost = (fullIso / iso * 100).roundToInt().coerceIn(boosts.first, maxOf(boosts.last, boosts.first))
            val total = if (isVeryDark) TOTAL_DARK_NS else TOTAL_NS
            val pictures = ceil(total / shutter.toDouble()).toInt().coerceIn(FEWEST, MOST)
            return BurstPlan(ManualSettings.Exposure(iso, shutter), boost, pictures)
        }
    }
}
