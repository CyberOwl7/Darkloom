package app.darkloom.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Brightens one corner of the sensor's 2 by 2 colour pattern, to undo the lens's dark edges. */
class ShadingMap(
    val left: Int, val top: Int, val stepX: Int, val stepY: Int,
    val columns: Int, val rows: Int,
    val originX: Double, val originY: Double, val spacingX: Double, val spacingY: Double,
    val values: FloatArray,
)

/** Undoes the lens's bending of straight lines. One set of six numbers for all colours, or one for each. */
class LensWarp(val terms: List<DoubleArray>, val centreX: Double, val centreY: Double)

/** What the camera was set to, as far as the file says. */
class Shot(val seconds: Double?, val aperture: Double?, val iso: Int?, val focalLength: Double?)

/**
 * A RAW photo as the sensor saw it, read from a DNG file. Places count from the corner of the
 * sensor's [width] by [height] active area; the picture itself is the crop inside it.
 */
class Dng private constructor(
    private val file: ByteBuffer,
    private val rowStarts: IntArray,
    val width: Int,
    val height: Int,
    val cropX: Int,
    val cropY: Int,
    val cropWidth: Int,
    val cropHeight: Int,
    /** 0 red, 1 green, 2 blue, for the 2 by 2 pattern in reading order. */
    val pattern: IntArray,
    val black: FloatArray,
    val white: Float,
    /** Quarter turns clockwise that put the picture upright. */
    val turns: Int,
    val colour: RawColour,
    /** In stops. */
    val baselineExposure: Float,
    val shading: List<ShadingMap>,
    val warp: LensWarp?,
    /** Noise of each colour: its variance is `scale * brightness + offset`, with brightness from 0 to 1. */
    val noise: List<Pair<Float, Float>>,
    val shot: Shot,
) {
    /** The sensor's own number at a place, before anything is done to it. */
    fun raw(x: Int, y: Int): Int = file.getShort(rowStarts[y] + 2 * x).toInt() and 0xFFFF

    companion object {
        /**
         * Null if the file is not a RAW photo of the kind phones make (16-bit, uncompressed, 2 by 2 pattern),
         * or needs a correction Darkloom does not know. Android's own decoder can still open those.
         */
        fun read(bytes: ByteBuffer): Dng? = try {
            Reader(bytes.duplicate()).read()
        } catch (_: RuntimeException) {
            // A damaged file points outside itself or leaves out something it must have.
            null
        }
    }

    private class Reader(private val file: ByteBuffer) {
        private class Entry(val type: Int, val count: Int, val at: Int)

        fun read(): Dng? {
            file.order(if (file.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            if (file.getShort(2).toInt() != 42) return null
            val main = directory(file.getInt(4))
            val parts = listOf(main) + main[SUB_DIRECTORIES]?.let { e -> numbers(e).map { directory(it.toInt()) } }.orEmpty()
            val raw = parts.find { it.first(PHOTOMETRIC) == CFA && (it.first(KIND) ?: 0) == 0 } ?: return null
            if (raw.first(COMPRESSION) != 1 || raw.first(BITS) != 16 || LINEARISATION in raw || STRIPS !in raw) return null
            if (raw.all(PATTERN_SIZE)?.map { it.toInt() } != listOf(2, 2)) return null

            val fullWidth = raw.first(WIDTH)!!
            val fullHeight = raw.first(HEIGHT)!!
            val (top, left, bottom, right) = raw.all(ACTIVE)?.map { it.toInt() } ?: listOf(0, 0, fullHeight, fullWidth)
            val strips = raw.all(STRIPS)!!
            val perStrip = raw.first(ROWS_PER_STRIP) ?: fullHeight
            val rowStarts = IntArray(bottom - top) {
                val row = it + top
                strips[row / perStrip].toInt() + (row % perStrip) * fullWidth * 2 + left * 2
            }
            val width = right - left
            val height = bottom - top
            if (rowStarts.any { it < 0 || it + width * 2 > file.limit() }) return null
            val cropStart = raw.all(CROP_START)?.map { it.toInt() } ?: listOf(0, 0)
            val cropSize = raw.all(CROP_SIZE)?.map { it.toInt() } ?: listOf(width, height)
            if (cropStart[0] + cropSize[0] > width || cropStart[1] + cropSize[1] > height) return null

            val blackSize = raw.all(BLACK_SIZE)?.map { it.toInt() } ?: listOf(1, 1)
            val blacks = raw.all(BLACK) ?: doubleArrayOf(0.0)
            val black = FloatArray(4) { blacks[(it / 2 % blackSize[0]) * blackSize[1] + it % 2 % blackSize[1]].toFloat() }
            val before = corrections(raw[EARLY_CORRECTIONS]) ?: return null
            val after = corrections(raw[LATE_CORRECTIONS]) ?: return null
            if (before.warp != null || after.shading.isNotEmpty()) return null

            val pattern = raw.all(PATTERN)!!.map { it.toInt() }.toIntArray()
            if (pattern.sorted() != listOf(0, 1, 1, 2)) return null
            val noise = (raw.all(NOISE) ?: main.all(NOISE))?.toList()?.chunked(2) { it[0].toFloat() to it[1].toFloat() }.orEmpty()
            return Dng(
                file, rowStarts, width, height, cropStart[0], cropStart[1], cropSize[0], cropSize[1], pattern, black,
                white = (raw.all(WHITE)?.first() ?: 65535.0).toFloat(),
                turns = mapOf(6 to 1, 3 to 2, 8 to 3)[main.first(ORIENTATION)] ?: 0,
                colour = colour(main) ?: return null,
                baselineExposure = main.all(BASELINE)?.first()?.toFloat() ?: 0f,
                shading = before.shading, warp = after.warp,
                noise = List(3) { noise.getOrNull(it) ?: noise.firstOrNull() ?: (0f to 0f) },
                shot = Shot(
                    main.all(EXPOSURE_TIME)?.first(), main.all(APERTURE)?.first(), main.first(ISO),
                    main.all(FOCAL_LENGTH)?.first(),
                ),
            )
        }

        private fun colour(main: Map<Int, Entry>): RawColour? {
            val balance = main.all(ANALOG_BALANCE)?.let(::diagonal) ?: IDENTITY
            fun light(illuminant: Int, toCamera: Int, calibration: Int, toXyz: Int): RawColour.Light? {
                val matrix = main.all(toCamera) ?: return null
                return RawColour.Light(
                    kelvin = KELVIN[main.first(illuminant)] ?: 6504.0,
                    toCamera = balance * (main.all(calibration) ?: IDENTITY) * matrix,
                    forward = main.all(toXyz),
                    calibration = balance * (main.all(calibration) ?: IDENTITY),
                )
            }
            val lights = listOfNotNull(
                light(LIGHT_1, TO_CAMERA_1, CALIBRATION_1, FORWARD_1),
                light(LIGHT_2, TO_CAMERA_2, CALIBRATION_2, FORWARD_2),
            ).sortedBy { it.kelvin }
            val neutral = main.all(NEUTRAL) ?: return null
            if (lights.isEmpty() || neutral.size != 3 || neutral.any { it <= 0 }) return null
            return RawColour(lights, neutral)
        }

        private class Corrections(val shading: List<ShadingMap>, val warp: LensWarp?)

        /** Null if there is a correction that may not be skipped and is not known here. */
        private fun corrections(entry: Entry?): Corrections? {
            if (entry == null) return Corrections(emptyList(), null)
            // This part of the file is always big-endian.
            val list = file.duplicate().order(ByteOrder.BIG_ENDIAN).apply { position(entry.at) }
            val maps = mutableListOf<ShadingMap>()
            var warp: LensWarp? = null
            repeat(list.getInt()) {
                val kind = list.getInt()
                list.getInt() // version
                val canSkip = list.getInt() and 1 != 0
                val end = list.getInt().let { it + list.position() }
                when {
                    kind == SHADING -> maps += shading(list)
                    kind == WARP && warp == null -> {
                        val terms = List(list.getInt()) { DoubleArray(6) { list.getDouble() } }
                        warp = LensWarp(terms, list.getDouble(), list.getDouble())
                        if (terms.size != 1 && terms.size != 3) return null
                    }
                    !canSkip -> return null
                }
                list.position(end)
            }
            if (maps.any { it.stepX !in 1..2 || it.stepY !in 1..2 }) return null
            return Corrections(maps, warp)
        }

        private fun shading(list: ByteBuffer): ShadingMap {
            val top = list.getInt()
            val left = list.getInt()
            repeat(4) { list.getInt() } // bottom, right, first plane and planes: the whole picture, which has one plane
            val stepY = list.getInt()
            val stepX = list.getInt()
            val rows = list.getInt()
            val columns = list.getInt()
            val spacingY = list.getDouble()
            val spacingX = list.getDouble()
            val originY = list.getDouble()
            val originX = list.getDouble()
            require(list.getInt() == 1)
            require(rows in 1..1000 && columns in 1..1000)
            val values = FloatArray(rows * columns) { list.getFloat() }
            return ShadingMap(left, top, stepX, stepY, columns, rows, originX, originY, spacingX, spacingY, values)
        }

        private fun directory(at: Int): Map<Int, Entry> {
            val count = file.getShort(at).toInt() and 0xFFFF
            return (0 until count).associate {
                val start = at + 2 + it * 12
                val type = file.getShort(start + 2).toInt()
                val values = file.getInt(start + 4)
                val fits = values.toLong() * SIZES.getOrElse(type) { 1 } <= 4
                (file.getShort(start).toInt() and 0xFFFF) to Entry(type, values, if (fits) start + 8 else file.getInt(start + 8))
            }
        }

        private fun numbers(e: Entry) = DoubleArray(e.count) {
            val at = e.at + it * SIZES[e.type]
            when (e.type) {
                1, 7 -> (file.get(at).toInt() and 0xFF).toDouble()
                3 -> (file.getShort(at).toInt() and 0xFFFF).toDouble()
                4, 13 -> (file.getInt(at).toLong() and 0xFFFFFFFF).toDouble()
                5 -> (file.getInt(at).toLong() and 0xFFFFFFFF).toDouble() / (file.getInt(at + 4).toLong() and 0xFFFFFFFF)
                10 -> file.getInt(at).toDouble() / file.getInt(at + 4)
                11 -> file.getFloat(at).toDouble()
                12 -> file.getDouble(at)
                else -> error("A kind of number a DNG does not use here")
            }
        }

        private fun Map<Int, Entry>.all(tag: Int) = this[tag]?.let(::numbers)
        private fun Map<Int, Entry>.first(tag: Int) = all(tag)?.firstOrNull()?.toInt()
    }
}

/** Bytes taken by each of the file format's kinds of number. */
private val SIZES = intArrayOf(1, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)

/** The light behind each of the format's numbers for it. */
private val KELVIN = mapOf(
    1 to 5500.0, 2 to 4230.0, 3 to 2850.0, 4 to 5500.0, 17 to 2856.0, 18 to 4874.0,
    19 to 6774.0, 20 to 5503.0, 21 to 6504.0, 22 to 7504.0, 23 to 5003.0, 24 to 3200.0,
)

private const val CFA = 32803
private const val SHADING = 9
private const val WARP = 1

private const val KIND = 254
private const val WIDTH = 256
private const val HEIGHT = 257
private const val BITS = 258
private const val COMPRESSION = 259
private const val PHOTOMETRIC = 262
private const val STRIPS = 273
private const val ORIENTATION = 274
private const val ROWS_PER_STRIP = 278
private const val SUB_DIRECTORIES = 330
private const val PATTERN_SIZE = 33421
private const val PATTERN = 33422
private const val EXPOSURE_TIME = 33434
private const val APERTURE = 33437
private const val ISO = 34855
private const val FOCAL_LENGTH = 37386
private const val LINEARISATION = 50712
private const val BLACK_SIZE = 50713
private const val BLACK = 50714
private const val WHITE = 50717
private const val CROP_START = 50719
private const val CROP_SIZE = 50720
private const val TO_CAMERA_1 = 50721
private const val TO_CAMERA_2 = 50722
private const val CALIBRATION_1 = 50723
private const val CALIBRATION_2 = 50724
private const val ANALOG_BALANCE = 50727
private const val NEUTRAL = 50728
private const val BASELINE = 50730
private const val LIGHT_1 = 50778
private const val LIGHT_2 = 50779
private const val ACTIVE = 50829
private const val FORWARD_1 = 50964
private const val FORWARD_2 = 50965
private const val EARLY_CORRECTIONS = 51009
private const val LATE_CORRECTIONS = 51022
private const val NOISE = 51041
