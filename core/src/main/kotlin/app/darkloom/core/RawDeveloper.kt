package app.darkloom.core

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * How a RAW photo is turned into a picture, before any look. Saved as JSON, so every setting needs a default.
 * [exposure] is in stops. Without [kelvin] and [tint] the camera's own white balance is used.
 * [noise] and [sharpness] run from 0 to 1.
 */
@Serializable
data class RawSettings(
    val exposure: Float = 0f,
    val kelvin: Float? = null,
    val tint: Float? = null,
    val noise: Float = 0.5f,
    val sharpness: Float = 0.3f,
)

/**
 * Develops a RAW photo on the processor, a tile at a time so that it never holds the whole picture.
 * The first step, [tiles], reads the sensor and is slow; the second, [colour], is fast enough to follow a slider.
 */
class RawDeveloper(private val dng: Dng) {
    /** Part of the picture as the sensor lies, in the camera's own colours, each from 0 to 1. */
    class Tile internal constructor(
        val x: Int, val y: Int, val width: Int, val height: Int,
        internal val step: Int, internal val red: FloatArray, internal val green: FloatArray, internal val blue: FloatArray,
    )

    /** Part of the finished, upright picture. */
    class Piece(val x: Int, val y: Int, val width: Int, val height: Int, val pixels: IntArray)

    val asShot get() = dng.colour.asShot

    /**
     * The upright size. [step] is 1 for the full picture, or an even number of sensor pixels on each side that become
     * one, which is faster and needs no guessing of colours.
     */
    fun size(step: Int = 1): Pair<Int, Int> {
        val (width, height) = lyingSize(step)
        return if (dng.turns % 2 == 0) width to height else height to width
    }

    private fun lyingSize(step: Int) = dng.cropWidth / step to dng.cropHeight / step

    /** Hands over every tile, several at a time and in any order. Depends on the noise and sharpness settings only. */
    fun tiles(settings: RawSettings, step: Int = 1, use: (Tile) -> Unit) {
        require(step == 1 || step % 2 == 0)
        val (width, height) = lyingSize(step)
        val columns = (width + TILE - 1) / TILE
        val rows = (height + TILE - 1) / TILE
        val idle = ConcurrentLinkedQueue<Scratch>()
        IntStream.range(0, columns * rows).parallel().forEach {
            val x = it % columns * TILE
            val y = it / columns * TILE
            val scratch = idle.poll() ?: Scratch()
            val tile = scratch.borrow { tile(scratch, settings, step, x, y, min(TILE, width - x), min(TILE, height - y)) }
            idle += scratch
            use(tile)
        }
    }

    /**
     * Working memory for one tile, used again for the next. New arrays for every tile came to gigabytes for one photo,
     * and the threads spent much of their time waiting for Android to free them. What is in an array is left over from before.
     */
    private class Scratch {
        private val arrays = ArrayList<FloatArray>()
        private var used = 0

        /** At least [size] long. It belongs to the caller until the [borrow] around it ends. */
        fun take(size: Int): FloatArray {
            if (used == arrays.size) arrays += FloatArray(0)
            // A little extra, because the next tile is often slightly larger.
            if (arrays[used].size < size) arrays[used] = FloatArray(size + size / 8)
            return arrays[used++]
        }

        inline fun <T> borrow(work: () -> T): T {
            val before = used
            return work().also { used = before }
        }
    }

    /** Pixels with the corrections applied but still on the sensor's grid, which the lens bends. */
    private class Patch(val x: Int, val y: Int, val width: Int, val height: Int, val planes: List<FloatArray>)

    private fun tile(scratch: Scratch, settings: RawSettings, step: Int, x: Int, y: Int, width: Int, height: Int): Tile {
        // Most lenses are described once for all three colours, and then each place is worked out only once.
        val grids = dng.warp?.let { warp -> warp.terms.map { Grid(step, Bend(warp, it, dng)) } } ?: listOf(Grid(step, null))
        val isStraight = dng.warp == null && dng.cropX % step == 0 && dng.cropY % step == 0

        var left = Double.MAX_VALUE
        var top = Double.MAX_VALUE
        var right = -Double.MAX_VALUE
        var bottom = -Double.MAX_VALUE
        for (grid in grids) for (py in (0 until height step 16) + (height - 1)) for (px in (0 until width step 16) + (width - 1)) {
            val gx = grid.x(x + px, y + py)
            val gy = grid.y(x + px, y + py)
            left = min(left, gx)
            right = max(right, gx)
            top = min(top, gy)
            bottom = max(bottom, gy)
        }
        // Two more on each side for smooth resampling, and one in case the lens bends most between the places tried.
        val extra = if (isStraight) 0 else 3
        val x0 = floor(left).toInt() - extra
        val y0 = floor(top).toInt() - extra
        val patch = patch(scratch, settings, step, x0, y0, ceil(right).toInt() + extra + 1 - x0, ceil(bottom).toInt() + extra + 1 - y0)
        val planes = List(3) { FloatArray(width * height) }
        if (isStraight) {
            for ((plane, to) in planes.withIndex()) for (py in 0 until height) {
                System.arraycopy(patch.planes[plane], (y0 - patch.y + py) * patch.width + x0 - patch.x, to, py * width, width)
            }
        } else for ((i, grid) in grids.withIndex()) {
            val share = if (grids.size == 1) 0..2 else i..i
            bend(grid, patch, patch.planes.slice(share).toTypedArray(), x, y, width, height, planes.slice(share).toTypedArray())
        }
        return Tile(x, y, width, height, step, planes[0], planes[1], planes[2])
    }

    /** Reads the pixels of a tile from where the lens put them, in all the colours given. */
    private fun bend(
        grid: Grid, patch: Patch, from: Array<FloatArray>, x: Int, y: Int, width: Int, height: Int, to: Array<FloatArray>,
    ) {
        for (py in 0 until height) {
            var gx = (grid.x(x, y + py) - patch.x).toFloat()
            var gy = (grid.y(x, y + py) - patch.y).toFloat()
            // No lens bends so much that a straight line between places this close is visibly wrong.
            for (start in 0 until width step BEND_STEP) {
                val nextX = (grid.x(x + start + BEND_STEP, y + py) - patch.x).toFloat()
                val nextY = (grid.y(x + start + BEND_STEP, y + py) - patch.y).toFloat()
                for (i in 0 until min(BEND_STEP, width - start)) {
                    val part = i / BEND_STEP.toFloat()
                    smooth(
                        from, patch.width, patch.height, gx + (nextX - gx) * part, gy + (nextY - gy) * part,
                        to, py * width + start + i,
                    )
                }
                gx = nextX
                gy = nextY
            }
        }
    }

    /**
     * Where the middle of an output pixel lies on the grid that is read. This runs for every pixel and colour, so it
     * returns plain numbers: a pair would be a new object each time, which is slow on a phone.
     */
    private inner class Grid(private val step: Int, private val bend: Bend?) {
        fun x(px: Int, py: Int): Double {
            val x = dng.cropX + (px + 0.5) * step
            return (if (bend == null) x else bend.x(x, dng.cropY + (py + 0.5) * step)) / step - 0.5
        }

        fun y(px: Int, py: Int): Double {
            val y = dng.cropY + (py + 0.5) * step
            return (if (bend == null) y else bend.y(dng.cropX + (px + 0.5) * step, y)) / step - 0.5
        }
    }

    /** [LensWarp] for one colour. Takes a straight picture's place and gives the sensor's. */
    private class Bend(warp: LensWarp, private val t: DoubleArray, dng: Dng) {
        private val cx = warp.centreX * dng.width
        private val cy = warp.centreY * dng.height
        private val reach = hypot(max(cx, dng.width - cx), max(cy, dng.height - cy))

        fun x(x: Double, y: Double): Double {
            val dx = (x - cx) / reach
            val dy = (y - cy) / reach
            val r = dx * dx + dy * dy
            return cx + reach * (dx * stretch(r) + 2 * t[4] * dx * dy + t[5] * (r + 2 * dx * dx))
        }

        fun y(x: Double, y: Double): Double {
            val dx = (x - cx) / reach
            val dy = (y - cy) / reach
            val r = dx * dx + dy * dy
            return cy + reach * (dy * stretch(r) + 2 * t[5] * dx * dy + t[4] * (r + 2 * dy * dy))
        }

        private fun stretch(r: Double) = t[0] + r * (t[1] + r * (t[2] + r * t[3]))
    }

    // Reading the sensor.

    /** What one of the pattern's four corners needs: its colour, and the maps that brighten it. */
    private inner class Corner(val index: Int) {
        val colour = dng.pattern[index]
        private val black = dng.black[index]
        private val scale = 1 / (dng.white - black)
        private val maps = dng.shading.filter {
            (index % 2 - it.left).mod(it.stepX) == 0 && (index / 2 - it.top).mod(it.stepY) == 0
        }

        /** Light from 0 to 1. A little below 0 is noise and is kept, so that dark areas do not brighten. */
        fun read(x: Int, y: Int): Float {
            var value = (dng.raw(x, y) - black) * scale
            for (map in maps) value *= map.at((x + 0.5) / dng.width, (y + 0.5) / dng.height)
            return min(value, 1f)
        }
    }

    private val corners = List(4) { Corner(it) }
    private val asShotNeutral = dng.colour.neutral(null)

    /** Reads, colours and cleans a patch of the grid, with some uncleaned pixels around it. Beyond the sensor's edge it repeats what is inside. */
    private fun patch(scratch: Scratch, settings: RawSettings, step: Int, x: Int, y: Int, width: Int, height: Int): Patch {
        // Cleaning looks further around in the full picture, where the same thing covers more pixels.
        val reach = if (step == 1) 6 else 3
        val edge = if (settings.noise > 0 || settings.sharpness > 0) 2 * reach + 1 else 0
        val w = width + 2 * edge
        val h = height + 2 * edge
        val planes = List(3) { scratch.take(w * h) }
        scratch.borrow {
            if (step == 1) demosaic(scratch, planes, x - edge, y - edge, w, h) else binned(planes, step, x - edge, y - edge, w, h)
            if (edge > 0) clean(scratch, planes, w, h, settings, reach, if (step == 1) 1f else 2f / (step * step))
        }
        return Patch(x - edge, y - edge, w, h, planes)
    }

    /** Mirrors a place back inside without changing which corner of the pattern it is. */
    private fun inside(at: Int, size: Int): Int {
        val last = size - 1
        val mirrored = if (at < 0) -at else if (at > last) 2 * last - at else at
        return mirrored.coerceIn(at.mod(2), last - (last - at).mod(2))
    }

    private fun binned(planes: List<FloatArray>, step: Int, x: Int, y: Int, width: Int, height: Int) {
        for (plane in planes) plane.fill(0f)
        for (row in 0 until height) for (column in 0 until width) {
            val px = (x + column).coerceIn(0, dng.width / step - 1) * step
            val py = (y + row).coerceIn(0, dng.height / step - 1) * step
            val at = row * width + column
            for (corner in corners) {
                var sum = 0f
                for (dy in corner.index / 2 until step step 2) for (dx in corner.index % 2 until step step 2) {
                    sum += corner.read(px + dx, py + dy)
                }
                planes[corner.colour][at] += sum * (if (corner.colour == 1) 2f else 4f) / (step * step)
            }
        }
    }

    /**
     * Works out the two colours each sensor pixel did not see from its neighbours, with the filters of Malvar, He and
     * Cutler ("High-quality linear interpolation for demosaicing", 2004).
     */
    private fun demosaic(scratch: Scratch, planes: List<FloatArray>, x: Int, y: Int, width: Int, height: Int) {
        val w = width + 4
        val h = height + 4
        // The filters expect a grey thing to be equally bright in all colours.
        val grid = scratch.take(w * h)
        for (row in 0 until h) for (column in 0 until w) {
            val px = inside(x - 2 + column, dng.width)
            val py = inside(y - 2 + row, dng.height)
            val corner = corners[(py and 1) * 2 + (px and 1)]
            grid[row * w + column] = corner.read(px, py) / asShotNeutral[corner.colour].toFloat()
        }
        val (red, green, blue) = planes
        for (row in 0 until height) for (column in 0 until width) {
            val i = (row + 2) * w + column + 2
            val kind = dng.pattern[(y + row and 1) * 2 + (x + column and 1)]
            val to = row * width + column
            val centre = grid[i]
            val beside = grid[i - 1] + grid[i + 1]
            val above = grid[i - w] + grid[i + w]
            val far = grid[i - 2] + grid[i + 2]
            val farAbove = grid[i - 2 * w] + grid[i + 2 * w]
            val diagonal = grid[i - w - 1] + grid[i - w + 1] + grid[i + w - 1] + grid[i + w + 1]
            if (kind == 1) {
                val along = (5 * centre + 4 * beside - diagonal - far + farAbove / 2) / 8
                val across = (5 * centre + 4 * above - diagonal - farAbove + far / 2) / 8
                green[to] = centre
                val redBeside = dng.pattern[(y + row and 1) * 2 + (x + column + 1 and 1)] == 0
                red[to] = if (redBeside) along else across
                blue[to] = if (redBeside) across else along
            } else {
                green[to] = (4 * centre + 2 * (beside + above) - far - farAbove) / 8
                val other = (6 * centre + 2 * diagonal - 1.5f * (far + farAbove)) / 8
                red[to] = if (kind == 0) centre else other
                blue[to] = if (kind == 2) centre else other
            }
        }
        for ((i, plane) in planes.withIndex()) {
            val scale = asShotNeutral[i].toFloat()
            for (at in 0 until width * height) plane[at] = min(plane[at] * scale, 1f)
        }
    }

    // Noise and sharpness.

    /**
     * Smooths what is no larger than the noise the camera expects at that brightness. Colour is smoothed more widely
     * than brightness, because the eye misses less there. [share] is how much noise is left after joining pixels.
     */
    private fun clean(scratch: Scratch, planes: List<FloatArray>, width: Int, height: Int, settings: RawSettings, reach: Int, share: Float) {
        val (red, green, blue) = planes
        val gain = FloatArray(3) { 1 / asShotNeutral[it].toFloat() }
        val size = width * height
        val light = scratch.take(size)
        // From here to the end, red and blue hold how far they are from the brightness.
        for (i in 0 until size) {
            val r = red[i] * gain[0]
            val b = blue[i] * gain[2]
            light[i] = (r + 2 * green[i] * gain[1] + b) / 4
            red[i] = r - light[i]
            blue[i] = b - light[i]
        }
        val boxes = Boxes(scratch, width, height)
        val amount = 4 * settings.noise * settings.noise * share
        val newLight: FloatArray
        if (amount > 0) {
            // The noise of the brightness, which is a quarter red, half green and a quarter blue.
            var scale = 0f
            var offset = 0f
            for ((colour, part) in listOf(1, 4, 1).withIndex()) {
                val (own, fixed) = dng.noise[colour]
                scale += amount * part / 16 * own * gain[colour]
                offset += amount * part / 16 * fixed * gain[colour] * gain[colour]
            }
            newLight = scratch.take(size)
            scratch.borrow { boxes.follow(light, boxes.Guide(light, reach / 3), scale, offset, newLight) }
            val guide = boxes.Guide(light, reach)
            // Zero noise reduction leaves the colours alone, and half already smooths them fully.
            val mix = min(1f, 2 * settings.noise)
            val smoothed = scratch.take(size)
            for (plane in listOf(red, blue)) {
                boxes.follow(plane, guide, 4 * scale, 4 * offset, smoothed)
                for (i in 0 until size) plane[i] += (smoothed[i] - plane[i]) * mix
            }
        } else {
            newLight = light
        }
        val blurred = if (settings.sharpness > 0) scratch.take(size).also { boxes.average(newLight, 1, it) } else newLight
        for (i in 0 until size) {
            // Limited, so that an edge gets crisper without a bright or dark line beside it.
            val limit = 0.25f * max(newLight[i], 0f)
            val l = newLight[i] + (2 * settings.sharpness * (newLight[i] - blurred[i])).coerceIn(-limit, limit)
            val r = l + red[i]
            val b = l + blue[i]
            red[i] = min(r / gain[0], 1f)
            green[i] = min((4 * l - r - b) / 2 / gain[1], 1f)
            blue[i] = min(b / gain[2], 1f)
        }
    }

    /** Averages over squares around every pixel, equally fast for any size of square. */
    private class Boxes(private val scratch: Scratch, private val width: Int, private val height: Int) {
        private val size = width * height

        /** [to] may be [from]. */
        fun average(from: FloatArray, reach: Int, to: FloatArray) = scratch.borrow {
            val across = scratch.take(size)
            for (y in 0 until height) {
                var sum = 0f
                val row = y * width
                for (x in 0 until min(reach, width)) sum += from[row + x]
                for (x in 0 until width) {
                    if (x + reach < width) sum += from[row + x + reach]
                    if (x - reach - 1 >= 0) sum -= from[row + x - reach - 1]
                    across[row + x] = sum / (min(x + reach, width - 1) - max(x - reach, 0) + 1)
                }
            }
            val sums = scratch.take(width)
            sums.fill(0f)
            for (y in 0 until min(reach, height)) for (x in 0 until width) sums[x] += across[y * width + x]
            for (y in 0 until height) {
                val row = y * width
                val share = 1f / (min(y + reach, height - 1) - max(y - reach, 0) + 1)
                if (y + reach < height) for (x in 0 until width) sums[x] += across[row + reach * width + x]
                if (y - reach - 1 >= 0) for (x in 0 until width) sums[x] -= across[row - (reach + 1) * width + x]
                for (x in 0 until width) to[row + x] = sums[x] * share
            }
        }

        /** The average of two pictures multiplied with each other. */
        private fun averageProduct(a: FloatArray, b: FloatArray, reach: Int, to: FloatArray) {
            for (i in 0 until size) to[i] = a[i] * b[i]
            average(to, reach, to)
        }

        /** What [follow] needs to know about the picture it follows, so that two colours can share it. */
        inner class Guide(val values: FloatArray, val reach: Int) {
            val mean = scratch.take(size).also { average(values, reach, it) }
            val squares = scratch.take(size).also { averageProduct(values, values, reach, it) }
        }

        /**
         * Smooths [values] except where they change together with the guide by more than noise explains: the guided
         * filter of He, Sun and Tang (2010), with the camera's own noise as its threshold. That grows with the light.
         */
        fun follow(values: FloatArray, guide: Guide, noiseScale: Float, noiseOffset: Float, to: FloatArray) = scratch.borrow {
            val light = guide.values
            val reach = guide.reach
            val isSame = values === light
            val meanValues = if (isSame) guide.mean else scratch.take(size).also { average(values, reach, it) }
            val both = if (isSame) guide.squares else scratch.take(size).also { averageProduct(values, light, reach, it) }
            val slope = scratch.take(size)
            val start = scratch.take(size)
            for (i in 0 until size) {
                val mean = guide.mean[i]
                val spread = max(guide.squares[i] - mean * mean, 0f)
                slope[i] = (both[i] - meanValues[i] * mean) / (spread + noiseScale * max(mean, 0f) + noiseOffset + 1e-9f)
                start[i] = meanValues[i] - slope[i] * mean
            }
            average(start, reach, start)
            average(slope, reach, slope)
            for (i in 0 until size) to[i] = slope[i] * light[i] + start[i]
        }
    }

    // Colour.

    /** Turns tiles into the finished picture with one set of colour settings. Safe to share between threads. */
    inner class Colour internal constructor(settings: RawSettings) {
        private val light = if (settings.kelvin == null && settings.tint == null) null else {
            WhitePoint(settings.kelvin?.toDouble() ?: asShot.kelvin, settings.tint?.toDouble() ?: asShot.tint)
        }
        private val gain = dng.colour.neutral(light).let { neutral -> FloatArray(3) { (1 / neutral[it]).toFloat() } }
        private val matrix = dng.colour.toScreen(light).let { m -> FloatArray(9) { m[it].toFloat() } }
        private val exposure = 2f.pow(settings.exposure + dng.baselineExposure)
        private val tone = Tone(white = gain.max() * 2f.pow(dng.baselineExposure))

        fun develop(tile: Tile): Piece {
            val turned = Turned(tile)
            val pixels = IntArray(tile.width * tile.height)
            val rgb = FloatArray(3)
            for (y in 0 until tile.height) for (x in 0 until tile.width) {
                val i = y * tile.width + x
                rgb[0] = tile.red[i]
                rgb[1] = tile.green[i]
                rgb[2] = tile.blue[i]
                balance(rgb)
                val r = (matrix[0] * rgb[0] + matrix[1] * rgb[1] + matrix[2] * rgb[2]) * exposure
                val g = (matrix[3] * rgb[0] + matrix[4] * rgb[1] + matrix[5] * rgb[2]) * exposure
                val b = (matrix[6] * rgb[0] + matrix[7] * rgb[1] + matrix[8] * rgb[2]) * exposure
                pixels[turned.at(x, y)] = OPAQUE or (tone.byte(r) shl 16) or (tone.byte(g) shl 8) or tone.byte(b)
            }
            return Piece(turned.x, turned.y, turned.width, turned.height, pixels)
        }

        /**
         * Applies the white balance. Where one colour reached the sensor's limit, the others tell how bright it was,
         * and where two did, the spot becomes white. Without this, bright clouds turn pink.
         */
        private fun balance(rgb: FloatArray) {
            val full0 = nearLimit(rgb[0])
            val full1 = nearLimit(rgb[1])
            val full2 = nearLimit(rgb[2])
            for (i in 0..2) rgb[i] *= gain[i]
            if (full0 + full1 + full2 == 0f) return
            val r = restored(rgb[0], full0, rgb[1], full1, rgb[2], full2)
            val g = restored(rgb[1], full1, rgb[0], full0, rgb[2], full2)
            val b = restored(rgb[2], full2, rgb[0], full0, rgb[1], full1)
            val brightest = max(r, max(g, b))
            val smallest = min(full0, min(full1, full2))
            val largest = max(full0, max(full1, full2))
            val second = full0 + full1 + full2 - smallest - largest
            rgb[0] = r + (brightest - r) * second
            rgb[1] = g + (brightest - g) * second
            rgb[2] = b + (brightest - b) * second
        }

        private fun nearLimit(value: Float): Float {
            val t = ((value - 0.9f) / 0.09f).coerceIn(0f, 1f)
            return t * t * (3 - 2 * t)
        }

        private fun restored(own: Float, full: Float, a: Float, fullA: Float, b: Float, fullB: Float): Float {
            val weight = 2 - fullA - fullB
            if (full == 0f || weight < 1e-3f) return own
            val others = (a * (1 - fullA) + b * (1 - fullB)) / weight
            return max(own, own + (others - own) * full)
        }
    }

    fun colour(settings: RawSettings) = Colour(settings)

    /** Where a tile and its pixels go once the picture stands upright. */
    private inner class Turned(private val tile: Tile) {
        private val lying = lyingSize(tile.step)
        val width = if (dng.turns % 2 == 0) tile.width else tile.height
        val height = if (dng.turns % 2 == 0) tile.height else tile.width
        val x = when (dng.turns) {
            0 -> tile.x
            1 -> lying.second - tile.y - tile.height
            2 -> lying.first - tile.x - tile.width
            else -> tile.y
        }
        val y = when (dng.turns) {
            0 -> tile.y
            1 -> tile.x
            2 -> lying.second - tile.y - tile.height
            else -> lying.first - tile.x - tile.width
        }

        fun at(px: Int, py: Int) = when (dng.turns) {
            0 -> py * width + px
            1 -> px * width + tile.height - 1 - py
            2 -> (tile.height - 1 - py) * width + tile.width - 1 - px
            else -> (tile.width - 1 - px) * width + py
        }
    }

    private companion object {
        const val TILE = 320
        const val BEND_STEP = 8
        const val OPAQUE = 0xFF shl 24
    }
}

/**
 * From linear light to the numbers a screen takes. Deepens shadows, leaves the middle alone and rolls off gently
 * towards [white], the brightest light the sensor can tell apart, so that bright things keep their detail.
 */
internal class Tone(private val white: Float) {
    private val table = FloatArray(STEPS + 1) { 255 * encode(curve((it.toFloat() / STEPS).let { s -> s * s * white })) }

    private fun curve(light: Float): Float {
        val u = (BRIGHTNESS * light).pow(CONTRAST)
        val top = (BRIGHTNESS * white).pow(CONTRAST)
        return u * (1 + u / (top * top)) / (1 + u)
    }

    private fun encode(v: Float) = if (v <= 0.0031308f) 12.92f * v else 1.055f * v.pow(1 / 2.4f) - 0.055f

    fun byte(light: Float): Int {
        if (!(light > 0)) return 0
        val at = sqrt(light / white) * STEPS
        if (at >= STEPS) return 255
        val low = at.toInt()
        return (table[low] + (table[low + 1] - table[low]) * (at - low) + 0.5f).toInt()
    }

    private companion object {
        const val STEPS = 2048

        // Chosen so that RAW photos from four phones come out as bright, deep and colourful as the same phones' JPEGs.
        const val BRIGHTNESS = 2f
        const val CONTRAST = 1.5f
    }
}

private fun ShadingMap.at(x: Double, y: Double): Float {
    val column = ((x - originX) / spacingX).coerceIn(0.0, columns - 1.0)
    val row = ((y - originY) / spacingY).coerceIn(0.0, rows - 1.0)
    val c = min(column.toInt(), max(columns - 2, 0))
    val r = min(row.toInt(), max(rows - 2, 0))
    val right = min(c + 1, columns - 1)
    val below = min(r + 1, rows - 1)
    val fx = (column - c).toFloat()
    val fy = (row - r).toFloat()
    val upper = values[r * columns + c] * (1 - fx) + values[r * columns + right] * fx
    val lower = values[below * columns + c] * (1 - fx) + values[below * columns + right] * fx
    return upper * (1 - fy) + lower * fy
}

/** Reads between pixels with the Catmull-Rom curve, which stays sharper than a plain average. */
private fun smooth(
    from: Array<FloatArray>, width: Int, height: Int, x: Float, y: Float, to: Array<FloatArray>, place: Int,
) {
    val x0 = floor(x).toInt()
    val y0 = floor(y).toInt()
    val fx = x - x0
    val fy = y - y0
    val a = weight(1 + fx)
    val b = weight(fx)
    val c = weight(1 - fx)
    val d = weight(2 - fx)
    val e = weight(1 + fy)
    val f = weight(fy)
    val g = weight(1 - fy)
    val h = weight(2 - fy)
    // The patch is a little larger than what is needed, so this only matters for a lens that bends in a strange way.
    val at = (y0 - 1).coerceIn(0, height - 4) * width + (x0 - 1).coerceIn(0, width - 4)
    for (plane in from.indices) {
        val p = from[plane]
        fun line(i: Int) = p[i] * a + p[i + 1] * b + p[i + 2] * c + p[i + 3] * d
        to[plane][place] = min(line(at) * e + line(at + width) * f + line(at + 2 * width) * g + line(at + 3 * width) * h, 1f)
    }
}

private fun weight(d: Float) = if (d < 1) 1 + d * d * (1.5f * d - 2.5f) else 2 + d * (-4 + d * (2.5f - 0.5f * d))
