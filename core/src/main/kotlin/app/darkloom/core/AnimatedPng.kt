package app.darkloom.core

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32

/**
 * An animated PNG, which Android itself shows as a still picture. Each frame is handed out as an ordinary PNG,
 * to be drawn over the ones before it as [Frame] says. Reads from [file] only what is asked for.
 */
class AnimatedPng private constructor(
    private val file: FileChannel,
    val width: Int,
    val height: Int,
    val frames: List<Frame>,
    private val header: ByteArray,
    /** Everything before the picture that it needs, such as its palette and colour space. */
    private val shared: ByteArray,
) {
    class Frame internal constructor(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val delayMs: Int,
        /** Whether it replaces what is under it, see-through parts included, instead of being painted over it. */
        val replaces: Boolean,
        val after: After,
    ) {
        /** Where its picture is in the file, in pieces. */
        internal val places = ArrayList<Long>()
        internal val sizes = ArrayList<Int>()
    }

    /** What happens to a frame's own area before the next one is drawn. */
    enum class After { KEEP, CLEAR, PUT_BACK }

    /** One frame alone, as a whole PNG file. */
    fun png(frame: Frame): ByteArray {
        val out = ByteArrayOutputStream(frame.sizes.sum() + shared.size + 128)
        out.write(SIGNATURE)
        ByteBuffer.wrap(header).putInt(0, frame.width).putInt(4, frame.height)
        out.chunk("IHDR", header)
        out.write(shared)
        for (i in frame.places.indices) out.chunk("IDAT", file.bytes(frame.places[i], frame.sizes[i]))
        out.chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    companion object {
        private val SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
        private const val LARGEST_SIDE = 16_384

        /** Settings are tiny, except for a colour profile. More than this is a damaged or hostile file. */
        private const val LARGEST_SETTING = 4 shl 20

        /** Null if the file is anything else, including a PNG that does not move. Stops reading as soon as it knows. */
        fun read(file: FileChannel): AnimatedPng? = try {
            if (file.bytes(0, SIGNATURE.size).contentEquals(SIGNATURE)) readChunks(file) else null
        } catch (_: EOFException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun readChunks(file: FileChannel): AnimatedPng? {
            var header: ByteArray? = null
            val shared = ByteArrayOutputStream()
            val frames = ArrayList<Frame>()
            var moves = false
            var at = SIGNATURE.size.toLong()
            // The end may be missing, as in an unfinished download. Then the frames that did arrive are shown.
            while (at + 8 <= file.size()) {
                val start = ByteBuffer.wrap(file.bytes(at, 8))
                val size = start.getInt()
                val type = String(start.array(), 4, 4, Charsets.ISO_8859_1)
                val data = at + 8
                if (size < 0 || data + size > file.size()) break
                at = data + size + 4
                when (type) {
                    "IHDR" -> {
                        require(size == 13)
                        header = file.bytes(data, size)
                    }
                    "acTL" -> moves = true
                    "fcTL" -> frames += frame(file.bytes(data, size))
                    // A picture before the first "fcTL" is only for programs that cannot play the animation.
                    "IDAT" -> {
                        if (!moves) return null
                        frames.lastOrNull()?.add(data, size)
                    }
                    "fdAT" -> {
                        require(size >= 4)
                        frames.lastOrNull()?.add(data + 4, size - 4)
                    }
                    "IEND" -> break
                    else -> if (frames.none { it.places.isNotEmpty() } && type != "tEXt" && type != "zTXt" && type != "iTXt" && type != "eXIf") {
                        require(size <= LARGEST_SETTING)
                        shared.chunk(type, file.bytes(data, size))
                    }
                }
            }
            if (header == null) return null
            val size = ByteBuffer.wrap(header)
            val width = size.getInt()
            val height = size.getInt()
            require(width in 1..LARGEST_SIDE && height in 1..LARGEST_SIDE)
            val whole = frames.filter { it.places.isNotEmpty() }
            for (frame in whole) {
                require(frame.width > 0 && frame.height > 0 && frame.x >= 0 && frame.y >= 0)
                require(frame.x.toLong() + frame.width <= width && frame.y.toLong() + frame.height <= height)
            }
            return if (whole.size > 1) AnimatedPng(file, width, height, whole, header, shared.toByteArray()) else null
        }

        private fun Frame.add(place: Long, size: Int) {
            places += place
            sizes += size
        }

        private fun frame(bytes: ByteArray): Frame {
            require(bytes.size == 26)
            val data = ByteBuffer.wrap(bytes, 4, 22)
            val width = data.getInt()
            val height = data.getInt()
            val x = data.getInt()
            val y = data.getInt()
            val delay = data.getShort().toInt() and 0xFFFF
            val parts = (data.getShort().toInt() and 0xFFFF).let { if (it == 0) 100 else it }
            val after = After.entries.getOrElse(data.get().toInt()) { After.KEEP }
            val delayMs = delay * 1000 / parts
            // As browsers do: files that ask for no delay at all were made for slower programs.
            return Frame(x, y, width, height, if (delayMs <= 10) 100 else delayMs, data.get().toInt() == 0, after)
        }

        private fun FileChannel.bytes(at: Long, size: Int): ByteArray {
            val buffer = ByteBuffer.allocate(size)
            while (buffer.hasRemaining()) {
                if (read(buffer, at + buffer.position()) < 0) throw EOFException()
            }
            return buffer.array()
        }

        private fun ByteArrayOutputStream.chunk(type: String, data: ByteArray) {
            val name = type.toByteArray(Charsets.ISO_8859_1)
            val check = CRC32().apply {
                update(name)
                update(data)
            }
            write(ByteBuffer.allocate(4).putInt(data.size).array())
            write(name)
            write(data)
            write(ByteBuffer.allocate(4).putInt(check.value.toInt()).array())
        }
    }
}
