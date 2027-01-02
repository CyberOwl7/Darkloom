package app.darkloom.core

/**
 * Camera settings that were judged by eye, because no phone reports them. Every maker exposes and colours its
 * pictures differently, so the best values differ between phones. Lenses, limits and RAW colour are not here: the
 * phone reports those itself. The defaults suit a phone nobody has tuned yet.
 */
data class CameraTuning(
    /** The phone these values were judged on, or null for the general ones. */
    val phone: String? = null,
    /** How bright the middle of a Natural and of an Enhanced picture should be, from 0 to 1, sRGB-encoded. */
    val naturalMiddle: Float = 0.46f,
    val enhancedMiddle: Float = 0.46f,
    /** Takes a colour cast out of Enhanced pictures, on the scale of [Look.temperature] and [Look.tint]. */
    val enhancedTemperature: Float = 0f,
    val enhancedTint: Float = 0f,
    /** How much of the usual extra colour Enhanced adds. Less than 1 is for a phone that adds much by itself. */
    val enhancedColour: Float = 1f,
    /**
     * Night mode begins below the first and ends above the second, in exposure values at ISO 100. Phones that say
     * themselves when it is dark do not need them.
     */
    val darkBelow: Float = 2.5f,
    val brightAbove: Float = 3.5f,
    /** How bright the middle and the brightest parts of a night photo may get, so that night still looks like night. */
    val nightMiddle: Float = 0.24f,
    val nightBrightest: Float = 0.75f,
    /** The contrast of night photos merged from several pictures. */
    val nightNaturalContrast: BurstContrast = BurstContrast(curve = 1.2f, local = 0.3f, fine = 2f, medium = 1.5f, coarse = 0.8f),
    val nightEnhancedContrast: BurstContrast = BurstContrast(curve = 1.25f, local = 0.5f, fine = 2f, medium = 1.8f, coarse = 1.5f),
    /** Close-ups begin and end at these shares of the nearest distance the main lens can focus on, in dioptres. */
    val closeFrom: Float = 0.85f,
    val closeUntil: Float = 0.6f,
) {
    init {
        // Otherwise the camera would go back and forth between two modes.
        require(darkBelow < brightAbove && closeUntil < closeFrom)
    }

    companion object {
        val GENERAL = CameraTuning()

        /**
         * By maker and Android's code name for the phone (Build.DEVICE), which stays the same in every country.
         * Only phones that were tried belong here. Every value is written out, so that better general values leave
         * a tuned phone as it is.
         */
        private val TUNED = mapOf(
            "google/blazer" to CameraTuning(
                phone = "Pixel 10 Pro",
                naturalMiddle = 0.46f,
                enhancedMiddle = 0.46f,
                enhancedTemperature = 0f,
                enhancedTint = 0f,
                enhancedColour = 1f,
                darkBelow = 2.5f,
                brightAbove = 3.5f,
                nightMiddle = 0.24f,
                nightBrightest = 0.75f,
                nightNaturalContrast = BurstContrast(curve = 1.2f, local = 0.3f, fine = 2f, medium = 1.5f, coarse = 0.8f),
                nightEnhancedContrast = BurstContrast(curve = 1.25f, local = 0.5f, fine = 2f, medium = 1.8f, coarse = 1.5f),
                closeFrom = 0.85f,
                closeUntil = 0.6f,
            ),
        )

        fun of(maker: String, device: String): CameraTuning = TUNED["$maker/$device".lowercase()] ?: GENERAL
    }
}
