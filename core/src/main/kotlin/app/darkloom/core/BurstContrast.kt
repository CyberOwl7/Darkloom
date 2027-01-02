package app.darkloom.core

import kotlin.math.exp
import kotlin.math.ln

/**
 * How much contrast a merged night photo gets, which is most of what makes it look sharp. [curve] spreads light and dark
 * apart over the whole picture, where 1 changes nothing. [local] makes things stand out from what is around them.
 * [fine], [medium] and [coarse] say how much stronger detail of each size gets, where it is more than grain.
 */
data class BurstContrast(
    val curve: Float = 1f, val local: Float = 0f, val fine: Float = 2f, val medium: Float = 1.2f, val coarse: Float = 0.2f,
) {
    companion object {
        val NONE = BurstContrast()
    }
}

/**
 * Turns each pixel's brightness into the factor for its red, green and blue, so that its colour stays as it is.
 * [blocks] is the light of each 8 by 8 pixels, and [light] the light of each tone in steps of a sixteenth.
 */
internal class ContrastMap(
    private val contrast: BurstContrast, private val blocks: FloatArray, private val width: Int, private val height: Int, light: FloatArray,
) {
    private val logs = FloatArray(light.size) { ln(maxOf(light[it], DARKEST)) }
    /** What [BurstContrast.curve] does to each tone. Above the middle it eases off, so that bright things keep their detail. */
    private val curves = FloatArray(light.size) {
        val above = logs[it] - MIDDLE
        maxOf(exp((contrast.curve - 1) * if (above > 0) above / (1 + above) else above), 0.35f)
    }
    /** Nothing in the darkest tones, which are mostly grain. */
    private val strengths = FloatArray(light.size) { contrast.local * ramp(8f, 30f, 255 * LookMath.toEncoded(light[it].coerceIn(0f, 1f))) }
    private val around = if (contrast.local > 0) surroundings() else null

    /** The most that [factor] gives the brightest tone without [BurstContrast.local]. */
    val most = curves.last()

    /** The row [y] of the surroundings, for [factor]. */
    fun row(y: Int, out: FloatArray) {
        val around = around ?: return
        val place = ((y + 0.5f) / BLOCK - 0.5f).coerceIn(0f, height - 1f)
        val upper = place.toInt()
        val lower = minOf(upper + 1, height - 1)
        val b = place - upper
        for (x in 0 until width) out[x] = around[upper * width + x] * (1 - b) + around[lower * width + x] * b
    }

    /** [tone] is where the cleaned brightness is in the list of tones. */
    fun factor(tone: Int, x: Int, row: FloatArray): Float {
        val strength = strengths[tone]
        if (strength == 0f) return curves[tone]
        val place = ((x + 0.5f) / BLOCK - 0.5f).coerceIn(0f, width - 1f)
        val left = place.toInt()
        val around = row[left] + (place - left) * (row[minOf(left + 1, width - 1)] - row[left])
        return curves[tone] * exp(strength * (logs[tone] - around)).coerceIn(0.6f, 1.6f)
    }

    /** A guided filter: soft within things, but it keeps their edges, because a plain blur would make those glow. */
    private fun surroundings(): FloatArray {
        val own = FloatArray(width * height) { ln(maxOf(blocks[it], DARKEST)) }
        val mean = average(own)
        val squares = average(FloatArray(own.size) { own[it] * own[it] })
        val slopes = FloatArray(own.size) {
            val variance = maxOf(squares[it] - mean[it] * mean[it], 0f)
            variance / (variance + SOFTNESS)
        }
        val rest = average(FloatArray(own.size) { mean[it] * (1 - slopes[it]) })
        val slope = average(slopes)
        return FloatArray(own.size) { slope[it] * own[it] + rest[it] }
    }

    /** Of 9 by 9 blocks. */
    private fun average(from: FloatArray): FloatArray {
        val across = FloatArray(from.size)
        rows(height) { y ->
            for (x in 0 until width) {
                val columns = maxOf(x - REACH, 0)..minOf(x + REACH, width - 1)
                var sum = 0f
                for (u in columns) sum += from[y * width + u]
                across[y * width + x] = sum / (columns.last - columns.first + 1)
            }
        }
        val out = FloatArray(from.size)
        rows(height) { y ->
            val lines = maxOf(y - REACH, 0)..minOf(y + REACH, height - 1)
            for (v in lines) for (x in 0 until width) out[y * width + x] += across[v * width + x]
            for (x in 0 until width) out[y * width + x] /= (lines.last - lines.first + 1).toFloat()
        }
        return out
    }

    companion object {
        const val BLOCK = 8
        private const val REACH = 4
        /** Differences in brightness well above the root of this are edges. */
        private const val SOFTNESS = 0.15f
        private const val DARKEST = 1e-4f
        /** The light that [BurstContrast.curve] leaves alone. */
        private val MIDDLE = ln(0.16f)
    }
}
