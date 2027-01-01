package app.darkloom.cutout

/** How much of each pixel belongs to the subject, from 0 to 1, row by row. */
internal class Mask(val width: Int, val height: Int, val values: FloatArray) {
    init {
        require(values.size == width * height)
    }

    /** Reads between pixels, with [x] and [y] in pixels of this mask. */
    fun at(x: Float, y: Float): Float {
        val left = x.toInt().coerceIn(0, width - 1)
        val top = y.toInt().coerceIn(0, height - 1)
        val right = minOf(left + 1, width - 1)
        val bottom = minOf(top + 1, height - 1)
        val across = (x - left).coerceIn(0f, 1f)
        val down = (y - top).coerceIn(0f, 1f)
        val upper = values[top * width + left] * (1 - across) + values[top * width + right] * across
        val lower = values[bottom * width + left] * (1 - across) + values[bottom * width + right] * across
        return upper * (1 - down) + lower * down
    }

    fun resized(newWidth: Int, newHeight: Int): Mask {
        val result = FloatArray(newWidth * newHeight)
        for (y in 0 until newHeight) {
            val from = (y + 0.5f) * height / newHeight - 0.5f
            for (x in 0 until newWidth) {
                result[y * newWidth + x] = at((x + 0.5f) * width / newWidth - 0.5f, from.coerceAtLeast(0f))
            }
        }
        return Mask(newWidth, newHeight, result)
    }

    /** Spreads the values over the full 0 to 1. Null if nothing stands out enough to be a subject. */
    fun stretched(): Mask? {
        val low = values.min()
        val high = values.max()
        if (high < LEAST_SURE || high - low < LEAST_SURE / 2) return null
        return Mask(width, height, FloatArray(values.size) { (values[it] - low) / (high - low) })
    }

    /** Makes what is almost gone see-through and what is almost whole solid. */
    fun withoutHaze() =
        Mask(width, height, FloatArray(values.size) { ((values[it] - HAZE) / (1 - 2 * HAZE)).coerceIn(0f, 1f) })

    /** Whether enough of what shows is solid. Where the model is unsure, it leaves faint pieces of many things. */
    fun isClear() = values.count { it > SOLID } >= LEAST_SOLID * values.count { it > VISIBLE }

    /** The smallest box around the subject, or null if there is none. */
    fun bounds(): Box? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (values[y * width + x] > VISIBLE) {
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }
        return if (right < 0) null else Box(left, top, right + 1, bottom + 1)
    }

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    private companion object {
        const val LEAST_SURE = 0.3f
        const val VISIBLE = 0.05f
        const val SOLID = 0.8f
        /** Chosen from about 100 photos: nothing up to 0.14 was usable, and the next had 0.24. */
        const val LEAST_SOLID = 0.2f
        const val HAZE = 0.05f
    }
}

/**
 * Moves the soft edges of [mask] onto the edges in the photo, using a guided filter (He, Sun and Tang, 2010).
 * [light] is the photo's brightness from 0 to 1, the same size as the mask.
 */
internal fun followEdges(mask: Mask, light: FloatArray, radius: Int, smoothness: Float = 1e-4f): Mask {
    val width = mask.width
    val height = mask.height
    fun average(values: FloatArray) = boxAverage(values, width, height, radius)
    val lightMean = average(light)
    val maskMean = average(mask.values)
    val lightSquare = average(FloatArray(light.size) { light[it] * light[it] })
    val both = average(FloatArray(light.size) { light[it] * mask.values[it] })
    val slope = FloatArray(light.size) {
        (both[it] - lightMean[it] * maskMean[it]) / (lightSquare[it] - lightMean[it] * lightMean[it] + smoothness)
    }
    val offset = FloatArray(light.size) { maskMean[it] - slope[it] * lightMean[it] }
    val slopeMean = average(slope)
    val offsetMean = average(offset)
    return Mask(width, height, FloatArray(light.size) { (slopeMean[it] * light[it] + offsetMean[it]).coerceIn(0f, 1f) })
}

/** The average of the square around each pixel. Takes the same time for any [radius]. */
internal fun boxAverage(values: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
    val across = FloatArray(values.size)
    for (y in 0 until height) averageLine(values, across, y * width, 1, width, radius)
    val result = FloatArray(values.size)
    for (x in 0 until width) averageLine(across, result, x, width, height, radius)
    return result
}

private fun averageLine(from: FloatArray, to: FloatArray, start: Int, step: Int, length: Int, radius: Int) {
    var sum = 0.0
    var count = 0
    for (i in 0 until minOf(radius, length)) {
        sum += from[start + i * step]
        count++
    }
    for (i in 0 until length) {
        if (i + radius < length) {
            sum += from[start + (i + radius) * step]
            count++
        }
        if (i - radius - 1 >= 0) {
            sum -= from[start + (i - radius - 1) * step]
            count--
        }
        to[start + i * step] = (sum / count).toFloat()
    }
}
