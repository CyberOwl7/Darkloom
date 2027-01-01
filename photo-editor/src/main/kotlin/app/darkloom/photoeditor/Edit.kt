package app.darkloom.photoeditor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkloom.core.Framing
import app.darkloom.core.Look
import app.darkloom.core.RawSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sin

/**
 * Everything done to one photo, as settings. The steps run in this order: [raw] for a RAW photo, the
 * removals, the look, the marks and then the framing. Saved as JSON, so every new setting needs a default.
 */
@Serializable
data class Edit(
    val look: Look = Look(),
    val framing: Framing = Framing(),
    val marks: List<Mark> = emptyList(),
    val raw: RawSettings = RawSettings(),
    val removals: List<Removal> = emptyList(),
)

/**
 * Something drawn on the photo. Places run from 0 to 1 across the original photo and sizes are parts
 * of its longer side, so marks stay on their spot when the photo is cropped or turned later.
 */
@Serializable
sealed interface Mark {
    val colour: Int
    val size: Float
}

/** A line drawn with a finger. [points] holds x and y in turn. */
@Serializable
@SerialName("stroke")
data class Stroke(
    override val colour: Int,
    override val size: Float,
    val points: List<Float>,
    val isHighlighter: Boolean = false,
) : Mark

/** Words centred on [x], [y]. [angle] is in degrees clockwise on the original photo. */
@Serializable
@SerialName("text")
data class Label(
    override val colour: Int,
    override val size: Float,
    val text: String,
    val x: Float,
    val y: Float,
    val angle: Float = 0f,
) : Mark

/** Moves points between the original photo, 0 to 1, and a canvas that [matrix] places it on. */
internal class Placement(private val matrix: FloatArray, private val width: Int, private val height: Int) {
    private val determinant = matrix[0] * matrix[4] - matrix[1] * matrix[3]
    private val longSide = maxOf(width, height)

    /** Canvas pixels in a mark of size 1. */
    val unit = kotlin.math.sqrt(kotlin.math.abs(determinant)) * longSide

    fun x(px: Float, py: Float) = matrix[0] * px * width + matrix[1] * py * height + matrix[2]
    fun y(px: Float, py: Float) = matrix[3] * px * width + matrix[4] * py * height + matrix[5]

    fun photoX(x: Float, y: Float) = (matrix[4] * (x - matrix[2]) - matrix[1] * (y - matrix[5])) / determinant / width
    fun photoY(x: Float, y: Float) = (matrix[0] * (y - matrix[5]) - matrix[3] * (x - matrix[2])) / determinant / height

    /** How far words at [angle] on the photo lean on the canvas. On a mirrored photo they stay readable. */
    fun canvasAngle(angle: Float): Float {
        val radians = Math.toRadians(angle.toDouble()).toFloat()
        val dx = matrix[0] * cos(radians) + matrix[1] * sin(radians)
        val dy = matrix[3] * cos(radians) + matrix[4] * sin(radians)
        return degrees(dy * determinant.sign, dx * determinant.sign)
    }

    /** The angle on the photo for words that should stand upright on the canvas. */
    fun uprightAngle(): Float = degrees(-matrix[3], matrix[4])

    private fun degrees(y: Float, x: Float) = Math.toDegrees(atan2(y, x).toDouble()).toFloat()

    /** Distance in canvas pixels from [x], [y] to the nearest part of [stroke]. */
    fun distance(stroke: Stroke, x: Float, y: Float): Float {
        val p = stroke.points
        var nearest = Float.MAX_VALUE
        for (i in 0 until p.size - 1 step 2) {
            val j = minOf(i + 2, p.size - 2)
            val ax = x(p[i], p[i + 1])
            val ay = y(p[i], p[i + 1])
            val bx = x(p[j], p[j + 1]) - ax
            val by = y(p[j], p[j + 1]) - ay
            val length = bx * bx + by * by
            val t = if (length == 0f) 0f else (((x - ax) * bx + (y - ay) * by) / length).coerceIn(0f, 1f)
            nearest = minOf(nearest, hypot(x - ax - t * bx, y - ay - t * by))
        }
        return nearest
    }
}

/** The steps the user can undo. A whole drag of a slider counts as one step. */
class History(start: Edit) {
    /** What is on screen, which runs ahead of the last step during a drag. */
    var current by mutableStateOf(start)
        private set
    private var steps by mutableStateOf(listOf(start))
    private var at by mutableStateOf(0)

    val canUndo get() = at > 0
    val canRedo get() = at < steps.lastIndex

    /** Shows a change that is still going on. [settle] makes it a step. */
    fun drag(edit: Edit) {
        current = edit
    }

    fun settle() {
        if (current == steps[at]) return
        steps = (steps.take(at + 1) + current).takeLast(LONGEST)
        at = steps.lastIndex
    }

    fun change(edit: Edit) {
        settle()
        current = edit
        settle()
    }

    fun undo() = go(at - 1)

    fun redo() = go(at + 1)

    private fun go(to: Int) {
        if (to !in steps.indices) return
        at = to
        current = steps[to]
    }

    private companion object {
        const val LONGEST = 200
    }
}
