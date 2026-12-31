package app.darkloom.core

/** A grid of flat colours. Flat patches survive video compression, so all paths can be compared. */
object TestChart {
    const val COLUMNS = 8
    const val ROWS = 5
    const val PATCH = 64
    const val WIDTH = COLUMNS * PATCH
    const val HEIGHT = ROWS * PATCH

    val patches: List<Int> = buildList {
        for (i in 0 until COLUMNS) grey(i * 255 / (COLUMNS - 1)).also(::add)
        val levels = intArrayOf(40, 120, 200)
        for (r in levels) for (g in levels) for (b in levels) add(rgb(r, g, b))
        // Skin tones, sky, foliage and near-clipping colours fill the last cells.
        add(rgb(241, 194, 165)); add(rgb(141, 85, 60)); add(rgb(110, 160, 215))
        add(rgb(80, 110, 50)); add(rgb(250, 240, 60))
    }

    init {
        check(patches.size == COLUMNS * ROWS)
    }

    fun pixels(): IntArray = IntArray(WIDTH * HEIGHT) { i ->
        patches[(i / WIDTH) / PATCH * COLUMNS + (i % WIDTH) / PATCH]
    }

    /**
     * Largest channel error, 0 to 255, between the middle of each patch in [pixels] and the
     * reference look.
     */
    fun worstError(pixels: IntArray, look: Look): Int {
        require(pixels.size == WIDTH * HEIGHT)
        val uniforms = look.uniforms()
        return patches.indices.maxOf { i ->
            val x = (i % COLUMNS) * PATCH + PATCH / 2
            val y = (i / COLUMNS) * PATCH + PATCH / 2
            difference(pixels[y * WIDTH + x], LookMath.apply(patches[i], uniforms))
        }
    }

    fun difference(a: Int, b: Int): Int = intArrayOf(16, 8, 0).maxOf { shift ->
        kotlin.math.abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF))
    }

    private fun grey(v: Int) = rgb(v, v, v)
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
