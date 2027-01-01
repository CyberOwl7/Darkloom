package app.darkloom.camera

import kotlin.math.ceil
import kotlin.math.roundToInt

/** How to take a dark scene by hand: [pictures] in a row, each with the same [exposure]. */
internal data class BurstPlan(val exposure: ManualSettings.Exposure, val pictures: Int) {
    companion object {
        /** A hand holds the phone steady about this long at 1x. */
        private const val LONGEST_NS = 1_000_000_000L / 6
        /** All pictures together. Longer gives less grain, and more people who move. */
        private const val TOTAL_NS = 1_330_000_000L
        private const val FEWEST = 6
        /** Each picture that waits to be merged takes about 19 MB. */
        private const val MOST = 10

        /**
         * [light] is ISO times seconds, as automatic exposure chose it. Returns null if the exposure cannot be set by
         * hand. A camera that runs out of ISO gives a darker picture, which is made up for after merging.
         */
        fun of(light: Float, zoom: Float, limits: ManualLimits): BurstPlan? {
            val isos = limits.iso ?: return null
            val shutters = limits.shutterNs ?: return null
            // Zooming in enlarges the shaking too.
            val steady = (LONGEST_NS / maxOf(zoom, 1f).toDouble()).toLong()
            val atLowestIso = (light / isos.first * 1e9).toLong()
            val shutter = minOf(steady, atLowestIso).coerceIn(shutters)
            val iso = (light / (shutter / 1e9)).roundToInt().coerceIn(isos)
            val pictures = ceil(TOTAL_NS / shutter.toDouble()).toInt().coerceIn(FEWEST, MOST)
            return BurstPlan(ManualSettings.Exposure(iso, shutter), pictures)
        }
    }
}
