package app.darkloom.camera

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Where a JPEG ends if only empty space follows, otherwise null. A phone's night mode may hand over its whole
 * buffer, most of which was never filled.
 */
internal fun endOfPaddedJpeg(file: FileChannel): Long? {
    val block = ByteBuffer.allocate(64 * 1024)
    var end = file.size()
    while (end > 0) {
        val start = maxOf(0, end - block.capacity())
        block.clear().limit((end - start).toInt())
        if (!file.fill(block, start)) return null
        val last = (block.limit() - 1 downTo 0).firstOrNull { block.get(it) != 0.toByte() }
        if (last != null) {
            end = start + last + 1
            break
        }
        end = start
    }
    if (end == file.size() || end < 4) return null
    val mark = ByteBuffer.allocate(2)
    if (!file.fill(mark, end - 2)) return null
    return end.takeIf { mark.get(0) == 0xFF.toByte() && mark.get(1) == 0xD9.toByte() }
}

private fun FileChannel.fill(buffer: ByteBuffer, from: Long): Boolean {
    while (buffer.hasRemaining()) if (read(buffer, from + buffer.position()) < 0) return false
    return true
}
