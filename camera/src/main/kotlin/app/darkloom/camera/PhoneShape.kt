package app.darkloom.camera

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** A small phone in 3D, drawn without a 3D library: it is one box with round corners. Plain Kotlin. */

/** Where the phone's right, its top and the front of its screen point. */
internal data class Pose(val right: Vec3, val top: Vec3, val front: Vec3) {
    fun place(point: Vec3) = right * point.x + top * point.y + front * point.z

    /** Turned around the phone's own axes by a rotation vector, in radians. */
    fun turned(by: Vec3): Pose {
        val angle = by.length
        if (angle < 1e-5f) return this
        val axis = by * (1 / angle)
        fun turn(v: Vec3) = v * cos(angle) + axis.cross(v) * sin(angle) + axis * (axis.dot(v) * (1 - cos(angle)))
        return Pose(
            place(turn(Vec3(1f, 0f, 0f))), place(turn(Vec3(0f, 1f, 0f))), place(turn(Vec3(0f, 0f, 1f))),
        )
    }

    companion object {
        /** In degrees, as in [Tilt]: [clockwise] is the whole turn, quarters included. */
        fun of(lean: Float, clockwise: Float): Pose {
            val p = lean.toRadians()
            val c = clockwise.toRadians()
            val right = Vec3(1f, 0f, 0f)
            val top = Vec3(0f, cos(p), -sin(p))
            return Pose(right * cos(c) - top * sin(c), right * sin(c) + top * cos(c), Vec3(0f, sin(p), cos(p)))
        }
    }
}

internal fun Float.toRadians() = this * PI.toFloat() / 180

private fun Vec3.cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

internal object PhoneShape {
    enum class Part { SIDE, FRONT, SCREEN, CAMERA }

    /** [points] are x and y in turn, with y downwards. The phone is about 1.6 high. [light] goes from 0 to 1. */
    class Face(val part: Part, val points: FloatArray, val light: Float)

    private const val HALF_WIDTH = 0.37f
    private const val HALF_HEIGHT = 0.78f
    private const val HALF_DEPTH = 0.05f
    private const val FROM_EYE = 4.5f
    /** Seen a little from the side and from above, because from straight ahead a phone is only a rectangle. */
    private val EYE = Pose.of(0f, 0f).turned(Vec3(0f, (-24f).toRadians(), 0f)).let { side ->
        val down = Pose.of(0f, 0f).turned(Vec3(14f.toRadians(), 0f, 0f))
        Pose(down.place(side.right), down.place(side.top), down.place(side.front))
    }
    private val LIGHT = Vec3(-0.35f, 0.75f, 0.56f)

    private val rim = roundRectangle(HALF_WIDTH, HALF_HEIGHT, 0.13f)
    private val screen = roundRectangle(HALF_WIDTH - 0.035f, HALF_HEIGHT - 0.035f, 0.1f)
    private val camera = List(12) {
        val a = it * 2 * PI.toFloat() / 12
        Vec3(0.035f * cos(a), 0.655f + 0.035f * sin(a), 0f)
    }

    /** Only the sides that can be seen, in the order to draw them. */
    fun faces(pose: Pose): List<Face> = buildList {
        for (i in rim.indices) {
            val a = rim[i]
            val b = rim[(i + 1) % rim.size]
            val outward = Vec3(b.y - a.y, a.x - b.x, 0f).let { it * (1 / it.length) }
            add(
                Part.SIDE, pose, outward,
                listOf(a.at(HALF_DEPTH), a.at(-HALF_DEPTH), b.at(-HALF_DEPTH), b.at(HALF_DEPTH)),
            )
        }
        val front = Vec3(0f, 0f, 1f)
        add(Part.FRONT, pose, front, rim.map { it.at(HALF_DEPTH) })
        add(Part.SCREEN, pose, front, screen.map { it.at(HALF_DEPTH) })
        add(Part.CAMERA, pose, front, camera.map { it.at(HALF_DEPTH) })
        // From behind there is no screen, only the back.
        if (none { it.part == Part.FRONT }) add(Part.FRONT, pose, front * -1f, rim.reversed().map { it.at(-HALF_DEPTH) })
    }

    /** The edge of the front, to show where the phone should be. */
    fun outline(pose: Pose): FloatArray = project(pose, rim.map { it.at(HALF_DEPTH) })

    private fun MutableList<Face>.add(part: Part, pose: Pose, outward: Vec3, corners: List<Vec3>) {
        val points = project(pose, corners)
        // y points down, so what faces the eye runs the other way round.
        if (area(points) >= 0) return
        add(Face(part, points, (0.35f + 0.65f * EYE.place(pose.place(outward)).dot(LIGHT)).coerceIn(0.15f, 1f)))
    }

    private fun project(pose: Pose, corners: List<Vec3>) = FloatArray(corners.size * 2).also { points ->
        corners.forEachIndexed { i, corner ->
            val seen = EYE.place(pose.place(corner))
            val size = FROM_EYE / (FROM_EYE - seen.z)
            points[2 * i] = seen.x * size
            points[2 * i + 1] = -seen.y * size
        }
    }

    private fun area(points: FloatArray): Float {
        var sum = 0f
        for (i in points.indices step 2) {
            val next = (i + 2) % points.size
            sum += points[i] * points[next + 1] - points[next] * points[i + 1]
        }
        return sum / 2
    }

    private fun Vec3.at(depth: Float) = copy(z = depth)

    /** Counterclockwise, seen from the front. */
    private fun roundRectangle(halfWidth: Float, halfHeight: Float, corner: Float): List<Vec3> {
        val steps = 5
        return (0 until 4).flatMap { quarter ->
            val x = (halfWidth - corner) * if (quarter == 0 || quarter == 3) 1 else -1
            val y = (halfHeight - corner) * if (quarter < 2) 1 else -1
            (0..steps).map {
                val a = (quarter + it / steps.toFloat()) * PI.toFloat() / 2
                Vec3(x + corner * cos(a), y + corner * sin(a), 0f)
            }
        }
    }
}
