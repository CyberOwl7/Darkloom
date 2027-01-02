package app.darkloom.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Where each place of one picture is in another: a plane seen from a slightly turned and moved camera. Places run from
 * -1 to 1 across the picture's width, around its middle, so the same numbers fit every size of the picture.
 */
internal class Warp(val p: FloatArray = FloatArray(8)) {
    /** A row of places, in 256ths of a pixel. Worked out at every 32nd pixel, which is exact enough in between. */
    fun line(y: Int, width: Int, height: Int): Line {
        val count = (width - 1) / 32 + 2
        val xs = IntArray(count)
        val ys = IntArray(count)
        val half = width / 2f
        val v = (y + 0.5f - height / 2f) / half
        for (i in 0 until count) {
            val u = (i * 32 + 0.5f - half) / half
            val depth = 1 + p[6] * u + p[7] * v
            xs[i] = (((u + p[0] * u + p[1] * v + p[2]) / depth * half + half - 0.5f) * 256).roundToInt()
            ys[i] = (((v + p[3] * u + p[4] * v + p[5]) / depth * half + height / 2f - 0.5f) * 256).roundToInt()
        }
        return Line(xs, ys)
    }

    class Line(private val xs: IntArray, private val ys: IntArray) {
        fun x(at: Int): Int = between(xs, at)
        fun y(at: Int): Int = between(ys, at)

        private fun between(values: IntArray, at: Int): Int {
            val i = at shr 5
            return values[i] + (((values[i + 1] - values[i]) * (at and 31)) shr 5)
        }
    }
}

internal class Step(val width: Int, val height: Int, val pixels: FloatArray) {
    fun half(): Step {
        val w = width / 2
        val h = height / 2
        val out = FloatArray(w * h)
        rows(h) { y ->
            var i = y * 2 * width
            for (x in 0 until w) {
                out[y * w + x] = (pixels[i] + pixels[i + 1] + pixels[i + width] + pixels[i + width + 1]) / 4
                i += 2
            }
        }
        return Step(w, h, out)
    }

    /** What is seen where [warp] puts a pixel, or NaN outside the picture. For single places; rows use [Warp.line]. */
    fun at(warp: Warp, x: Int, y: Int): Float {
        val p = warp.p
        val half = width / 2f
        val u = (x + 0.5f - half) / half
        val v = (y + 0.5f - height / 2f) / half
        val depth = 1 + p[6] * u + p[7] * v
        return at((u + p[0] * u + p[1] * v + p[2]) / depth * half + half - 0.5f, (v + p[3] * u + p[4] * v + p[5]) / depth * half + height / 2f - 0.5f)
    }

    private fun at(x: Float, y: Float): Float {
        if (!(x >= 0 && y >= 0 && x < width - 1 && y < height - 1)) return Float.NaN
        val left = x.toInt()
        val top = y.toInt()
        val a = x - left
        val b = y - top
        val i = top * width + left
        return (pixels[i] * (1 - a) + pixels[i + 1] * a) * (1 - b) + (pixels[i + width] * (1 - a) + pixels[i + width + 1] * a) * b
    }
}

/** A picture's brightness at half size, a quarter and so on. Small ones have little grain and show large shifts. */
internal class Steps private constructor(private val steps: List<Step>) {
    val quarter get() = steps[1]

    /** Finds where [other] shows the same things, or null if it seems to show something else. */
    fun lineUp(other: Steps, guess: Warp): Warp? {
        val smallest = steps.lastIndex
        val warp = Warp(guess.p.copyOf())
        shift(steps[smallest], other.steps[smallest], warp)
        for (i in smallest downTo 0) {
            if (!refine(steps[i], other.steps[i], warp, every = if (i == 0) 4 else if (i == 1) 2 else 1)) return null
        }
        return warp
    }

    /** Tries every shift around the guess. The smallest picture is small enough for that. */
    private fun shift(base: Step, other: Step, warp: Warp) {
        val w = base.width
        val h = base.height
        val reach = w / 10
        val half = w / 2f
        val fromX = (warp.p[2] * half).roundToInt()
        val fromY = (warp.p[5] * half).roundToInt()
        val side = 2 * reach + 1
        val errors = FloatArray(side * side)
        rows(side) { row ->
            for (column in 0 until side) {
                val dx = fromX + column - reach
                val dy = fromY + row - reach
                var sum = 0f
                var count = 0
                for (y in maxOf(0, -dy) until minOf(h, h - dy)) for (x in maxOf(0, -dx) until minOf(w, w - dx)) {
                    // Large differences count less, as those are often things that moved.
                    val off = abs(base.pixels[y * w + x] - other.pixels[(y + dy) * w + x + dx])
                    sum += minOf(off, 20f)
                    count++
                }
                errors[row * side + column] = if (count > w * h / 2) sum / count else Float.MAX_VALUE
            }
        }
        val best = errors.indices.minByOrNull { errors[it] } ?: return
        warp.p[2] = (fromX + best % side - reach) / half
        warp.p[5] = (fromY + best / side - reach) / half
    }

    /** Gauss-Newton: follows the slopes of the picture to where the remaining difference is least. */
    private fun refine(base: Step, other: Step, warp: Warp, every: Int): Boolean {
        val w = base.width
        val h = base.height
        val half = w / 2f
        val p = warp.p
        var allowed = 0f
        repeat(MOST_ROUNDS) { round ->
            val count = (h - 2) / every
            // For each row: 36 products, 8 differences, and how many pixels took part.
            val sums = arrayOfNulls<DoubleArray>(count)
            val offs = Array(count) { IntArray(OFFS) }
            val limit = allowed
            rows(count) { row ->
                val y = 1 + row * every
                val v = (y + 0.5f - h / 2f) / half
                val sum = DoubleArray(45)
                val j = FloatArray(8)
                val own = offs[row]
                for (x in 1 until w - 1 step every) {
                    val seen = other.at(warp, x, y)
                    if (seen.isNaN()) continue
                    val i = y * w + x
                    val off = seen - base.pixels[i]
                    own[minOf((abs(off) * 8).toInt(), OFFS - 1)]++
                    if (limit == 0f) continue
                    val far = off / limit
                    if (abs(far) >= 1) continue
                    val trust = (1 - far * far) * (1 - far * far)
                    // In differences per half a picture width, as the warp counts.
                    val slopeX = (base.pixels[i + 1] - base.pixels[i - 1]) / 2 * half
                    val slopeY = (base.pixels[i + w] - base.pixels[i - w]) / 2 * half
                    if (slopeX == 0f && slopeY == 0f) continue
                    val u = (x + 0.5f - half) / half
                    j[0] = slopeX * u
                    j[1] = slopeX * v
                    j[2] = slopeX
                    j[3] = slopeY * u
                    j[4] = slopeY * v
                    j[5] = slopeY
                    val along = -(slopeX * u + slopeY * v)
                    j[6] = along * u
                    j[7] = along * v
                    var at = 0
                    for (a in 0 until 8) {
                        val weighted = trust * j[a]
                        for (b in a until 8) sum[at++] += (weighted * j[b]).toDouble()
                        sum[36 + a] += (weighted * off).toDouble()
                    }
                    sum[44] += 1.0
                }
                sums[row] = sum
            }
            val usual = usual(offs) ?: return false
            allowed = 4.7f * usual
            if (round == 0) return@repeat
            val total = DoubleArray(45)
            for (sum in sums) if (sum != null) for (i in total.indices) total[i] += sum[i]
            if (total[44] < 500) return false
            val step = solve(total, p, usual) ?: return false
            var largest = 0f
            for (i in 0 until 8) {
                p[i] -= step[i].toFloat()
                largest = maxOf(largest, abs(step[i]).toFloat() * half)
            }
            if (largest < 0.02f) return true
        }
        return true
    }

    /** The usual size of a difference: what grain causes, if the pictures are lined up. */
    private fun usual(offs: Array<IntArray>): Float? {
        val all = IntArray(OFFS)
        for (own in offs) for (i in all.indices) all[i] += own[i]
        val count = all.sum()
        if (count < 500) return null
        var seen = 0
        val middle = all.indices.first { seen += all[it]; seen >= count / 2 }
        return maxOf(1.48f * (middle + 0.5f) / 8, 0.3f)
    }

    private fun solve(total: DoubleArray, p: FloatArray, usual: Float): DoubleArray? {
        val rows = Array(8) { DoubleArray(9) }
        var at = 0
        for (a in 0 until 8) for (b in a until 8) {
            rows[a][b] = total[at]
            rows[b][a] = total[at++]
        }
        for (a in 0 until 8) {
            rows[a][8] = total[36 + a]
            // Hands turn a camera only a little within a second, which decides where the picture is too plain to tell.
            val stiffness = if (a == 2 || a == 5) 0.0 else (usual / TURN).let { (it * it).toDouble() }
            rows[a][a] += stiffness + 1e-6
            rows[a][8] += stiffness * p[a]
        }
        for (a in 0 until 8) {
            val pivot = (a until 8).maxByOrNull { abs(rows[it][a]) } ?: return null
            rows[a] = rows[pivot].also { rows[pivot] = rows[a] }
            if (abs(rows[a][a]) < 1e-9) return null
            for (b in 0 until 8) {
                if (b == a) continue
                val factor = rows[b][a] / rows[a][a]
                for (c in a..8) rows[b][c] -= factor * rows[a][c]
            }
        }
        return DoubleArray(8) { rows[it][8] / rows[it][it] }
    }

    companion object {
        private const val MOST_ROUNDS = 8
        private const val OFFS = 512
        private const val TURN = 0.01f

        /** [tones] turns a stored tone into the one it would have had with the base's exposure. */
        fun of(luma: ByteArray, width: Int, height: Int, tones: FloatArray): Steps {
            val w = width / 2
            val h = height / 2
            val half = FloatArray(w * h)
            rows(h) { y ->
                var i = y * 2 * width
                for (x in 0 until w) {
                    half[y * w + x] = (tones[luma[i].toInt() and 0xFF] + tones[luma[i + 1].toInt() and 0xFF] +
                        tones[luma[i + width].toInt() and 0xFF] + tones[luma[i + width + 1].toInt() and 0xFF]) / 4
                    i += 2
                }
            }
            val steps = mutableListOf(Step(w, h, half))
            while (steps.last().width >= 200 || steps.size < 3) steps += steps.last().half()
            return Steps(steps)
        }
    }
}
