package app.darkloom.core

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * How a picture is turned and cropped. The steps are: quarter [turns] clockwise, [flip] left to
 * right, straighten by [angle] degrees clockwise while zooming in just enough to leave no empty
 * corners, then cut out the box from [left], [top] to [right], [bottom], each from 0 to 1.
 */
@Serializable
data class Framing(
    val turns: Int = 0,
    val flip: Boolean = false,
    val angle: Float = 0f,
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    private val sideways get() = turns % 2 != 0

    /** Width divided by height after turning, before the crop. */
    fun frameAspect(width: Int, height: Int): Float =
        if (sideways) height.toFloat() / width else width.toFloat() / height

    private fun zoom(width: Int, height: Int): Float {
        val aspect = frameAspect(width, height)
        val radians = Math.toRadians(abs(angle).toDouble())
        return (cos(radians) + sin(radians) * maxOf(aspect, 1 / aspect)).toFloat()
    }

    /** The size to save at, so that no detail of a [width] by [height] picture is lost or made up. */
    fun outputSize(width: Int, height: Int): Pair<Int, Int> {
        val zoom = zoom(width, height)
        val frameWidth = if (sideways) height else width
        val frameHeight = if (sideways) width else height
        // The small addition stops a rounding error from losing a whole row.
        return ((right - left) * frameWidth / zoom + 0.01f).toInt().coerceAtLeast(1) to
            ((bottom - top) * frameHeight / zoom + 0.01f).toInt().coerceAtLeast(1)
    }

    /**
     * Maps a pixel of the picture to a pixel of the result: `x' = m0 x + m1 y + m2` and
     * `y' = m3 x + m4 y + m5`. The result is [scale] times its [outputSize].
     */
    fun placement(width: Int, height: Int, scale: Float = 1f): FloatArray {
        val quarter = Math.floorMod(turns, 4)
        // Quarter turns are written out so that they stay exact.
        val c = floatArrayOf(1f, 0f, -1f, 0f)[quarter]
        val s = floatArrayOf(0f, 1f, 0f, -1f)[quarter]
        val mirror = if (flip) -1f else 1f
        val radians = Math.toRadians(angle.toDouble())
        val ca = cos(radians).toFloat()
        val sa = sin(radians).toFloat()
        val a = scale * (ca * mirror * c - sa * s)
        val b = scale * (-ca * mirror * s - sa * c)
        val d = scale * (sa * mirror * c + ca * s)
        val e = scale * (-sa * mirror * s + ca * c)
        val zoom = zoom(width, height)
        val frameWidth = if (sideways) height else width
        val frameHeight = if (sideways) width else height
        val centreX = scale * frameWidth / zoom * (0.5f - left)
        val centreY = scale * frameHeight / zoom * (0.5f - top)
        return floatArrayOf(
            a, b, centreX - a * width / 2 - b * height / 2,
            d, e, centreY - d * width / 2 - e * height / 2,
        )
    }

    /** Turns what the user sees, crop box included, a quarter clockwise. */
    fun turned() = copy(
        // Turning a mirrored picture clockwise is turning the original the other way.
        turns = Math.floorMod(if (flip) turns - 1 else turns + 1, 4),
        left = 1 - bottom, top = left, right = 1 - top, bottom = right,
    )

    /** Mirrors what the user sees, crop box included. Subtracting keeps a level photo at 0 instead of -0. */
    fun flipped() = copy(flip = !flip, angle = 0f - angle, left = 1 - right, right = 1 - left)

    fun uncropped() = copy(left = 0f, top = 0f, right = 1f, bottom = 1f)

    /** The largest box of one shape around the middle of the current one. Both values are width / height. */
    fun cropTo(aspect: Float, frameAspect: Float): Framing {
        val relative = aspect / frameAspect
        val w = minOf(1f, relative)
        val h = minOf(1f, 1 / relative)
        val x = ((left + right - w) / 2).coerceIn(0f, 1 - w)
        val y = ((top + bottom - h) / 2).coerceIn(0f, 1 - h)
        return copy(left = x, top = y, right = x + w, bottom = y + h)
    }

    fun moveCrop(dx: Float, dy: Float): Framing {
        val x = dx.coerceIn(-left, 1 - right)
        val y = dy.coerceIn(-top, 1 - bottom)
        return copy(left = left + x, right = right + x, top = top + y, bottom = bottom + y)
    }

    /**
     * Drags one side or corner of the box. [sideX] is -1 for the left, 1 for the right and 0 for
     * neither, and [sideY] the same for top and bottom. [relativeAspect] keeps the box's width
     * divided by its height, both as parts of the frame; it needs a corner.
     */
    fun dragCrop(sideX: Int, sideY: Int, dx: Float, dy: Float, relativeAspect: Float? = null): Framing {
        if (relativeAspect == null) {
            return copy(
                left = if (sideX < 0) (left + dx).coerceIn(0f, right - SMALLEST) else left,
                right = if (sideX > 0) (right + dx).coerceIn(left + SMALLEST, 1f) else right,
                top = if (sideY < 0) (top + dy).coerceIn(0f, bottom - SMALLEST) else top,
                bottom = if (sideY > 0) (bottom + dy).coerceIn(top + SMALLEST, 1f) else bottom,
            )
        }
        if (sideX == 0 || sideY == 0) return this
        val roomX = if (sideX > 0) 1 - left else right
        val roomY = if (sideY > 0) 1 - top else bottom
        val largest = minOf(roomX, roomY * relativeAspect)
        val smallest = minOf(maxOf(SMALLEST, SMALLEST * relativeAspect), largest)
        val wanted = maxOf(right - left + dx * sideX, (bottom - top + dy * sideY) * relativeAspect)
        val w = wanted.coerceIn(smallest, largest)
        val h = w / relativeAspect
        return copy(
            left = if (sideX < 0) right - w else left,
            right = if (sideX > 0) left + w else right,
            top = if (sideY < 0) bottom - h else top,
            bottom = if (sideY > 0) top + h else bottom,
        )
    }

    // Not private, or other modules could not save a Framing.
    companion object {
        private const val SMALLEST = 0.05f
    }
}
