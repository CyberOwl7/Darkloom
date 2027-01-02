package app.darkloom.core

/**
 * How much brighter a dark picture gets on an HDR screen when the phone did not say so itself, as with its night
 * mode. An ordinary screen shows no difference.
 */
object Glow {
    private const val MOST_STOPS = 0.8f

    /** In stops, for the brightest parts. A bright picture gets none, because all of it would only glare. */
    fun stops(scene: Scene): Float = MOST_STOPS * (1 - ramp(0.25f, 0.4f, scene.middle))

    /** The share of [stops] that a pixel gets. Shadows get none, so the grain in them stays unseen. */
    fun share(pixel: Int): Float {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return ramp(0f, 0.5f, (Look.LUMA_R * r + Look.LUMA_G * g + Look.LUMA_B * b) / 255f)
    }
}
