package app.darkloom.photoeditor

import kotlin.math.abs

// Plain arithmetic on square pictures of `side` by `side` pixels, so that it can be tested without a phone.

/**
 * Covers what the user drew a ring around. [cover] says from 0 to 1 how much of each pixel is covered. A hole in it of
 * more than [most] pixels stays open, or a ring around half the photo would replace all of that.
 */
internal fun fillEnclosed(cover: FloatArray, side: Int, most: Float) {
    val seen = BooleanArray(cover.size) { cover[it] >= 1 }
    val area = IntArray(cover.size)
    for (start in cover.indices) {
        if (seen[start]) continue
        var count = 0
        var isOpen = false
        fun visit(x: Int, y: Int) {
            if (x < 0 || y < 0 || x >= side || y >= side) {
                isOpen = true
            } else if (!seen[y * side + x]) {
                seen[y * side + x] = true
                area[count++] = y * side + x
            }
        }
        visit(start % side, start / side)
        var next = 0
        while (next < count) {
            val x = area[next] % side
            val y = area[next++] / side
            visit(x - 1, y)
            visit(x + 1, y)
            visit(x, y - 1)
            visit(x, y + 1)
        }
        if (!isOpen && count <= most) for (i in 0 until count) cover[area[i]] = 1f
    }
}

/**
 * Takes away the small step in brightness or colour that the model leaves along the edge of what it made up, which
 * shows in a plain sky. Measures the step all along the edge and evens it out across the whole [hole].
 */
internal fun level(photo: IntArray, filled: IntArray, hole: BooleanArray, side: Int): IntArray {
    val isEdge = BooleanArray(hole.size) { i ->
        val x = i % side
        val isInside = (x == 0 || hole[i - 1]) && (x == side - 1 || hole[i + 1]) &&
            (i < side || hole[i - side]) && (i >= side * (side - 1) || hole[i + side])
        hole[i] && !isInside
    }
    val isNear = BooleanArray(hole.size)
    forEachPixel(0, 0, side, side, side) { x, y ->
        if (isEdge[y * side + x]) {
            forEachPixel(x - NEAR, y - NEAR, x + NEAR + 1, y + NEAR + 1, side) { a, b -> isNear[b * side + a] = true }
        }
    }

    // One step for each short piece of the edge: where it is, how long it is, and its red, green and blue.
    val steps = ArrayList<FloatArray>()
    for (top in 0 until side step PIECE) for (left in 0 until side step PIECE) {
        val step = FloatArray(6)
        forEachPixel(left, top, left + PIECE, top + PIECE, side) { x, y ->
            if (isEdge[y * side + x]) {
                step[0] += x.toFloat()
                step[1] += y.toFloat()
                step[2]++
            }
        }
        if (step[2] == 0f) continue
        val inside = FloatArray(4)
        val outside = FloatArray(4)
        forEachPixel(left - NEAR, top - NEAR, left + PIECE + NEAR, top + PIECE + NEAR, side) { x, y ->
            val i = y * side + x
            if (isNear[i]) {
                val sum = if (hole[i]) inside else outside
                for (c in 0..2) sum[c] += ((if (hole[i]) filled else photo)[i] shr 16 - 8 * c and 255).toFloat()
                sum[3]++
            }
        }
        for (c in 0..2) step[3 + c] = outside[c] / outside[3] - inside[c] / inside[3]
        // A large step is the edge of some object, which has to stay.
        val keep = (2 - (3..5).maxOf { abs(step[it]) } / LARGEST_STEP).coerceIn(0f, 1f)
        for (c in 3..5) step[c] *= keep
        step[0] /= step[2]
        step[1] /= step[2]
        steps += step
    }
    if (steps.isEmpty()) return filled

    return IntArray(filled.size) { i ->
        if (!hole[i]) return@IntArray filled[i]
        // Counted by the square of the distance. For a round hole, no other way is smoother.
        val sum = FloatArray(4)
        for (step in steps) {
            val dx = i % side - step[0]
            val dy = i / side - step[1]
            val weight = step[2] / (dx * dx + dy * dy + 1)
            for (c in 0..2) sum[c] += step[3 + c] * weight
            sum[3] += weight
        }
        var colour = filled[i] ushr 24
        for (c in 0..2) colour = colour shl 8 or ((filled[i] shr 16 - 8 * c and 255) + sum[c] / sum[3] + 0.5f).toInt().coerceIn(0, 255)
        colour
    }
}

private inline fun forEachPixel(left: Int, top: Int, right: Int, bottom: Int, side: Int, action: (x: Int, y: Int) -> Unit) {
    for (y in maxOf(top, 0) until minOf(bottom, side)) for (x in maxOf(left, 0) until minOf(right, side)) action(x, y)
}

/** How far from the edge a pixel still counts for the step. */
private const val NEAR = 3
private const val PIECE = 8

/** In levels of 255. */
private const val LARGEST_STEP = 12f
