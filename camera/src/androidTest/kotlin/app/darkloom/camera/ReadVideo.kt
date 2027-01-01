package app.darkloom.camera

import android.content.Context
import android.graphics.Color
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri

/** Gives a small copy of every picture in an SDR video, in order. Far faster than MediaMetadataRetriever. */
internal fun readVideo(context: Context, video: Uri, width: Int, height: Int, onPicture: (IntArray, timeUs: Long) -> Unit) {
    val file = MediaExtractor().apply { setDataSource(context, video, null) }
    val track = (0 until file.trackCount).first { file.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
    file.selectTrack(track)
    val format = file.getTrackFormat(track)
    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    try {
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var isRead = false
        var isFullRange = false
        while (true) {
            val input = if (isRead) -1 else codec.dequeueInputBuffer(0)
            if (input >= 0) {
                val size = file.readSampleData(codec.getInputBuffer(input)!!, 0)
                isRead = size < 0
                codec.queueInputBuffer(
                    input, 0, maxOf(size, 0), maxOf(file.sampleTime, 0), if (isRead) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                )
                file.advance()
            }
            val output = codec.dequeueOutputBuffer(info, 5_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                isFullRange = codec.outputFormat.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL
            }
            if (output < 0) continue
            if (info.size > 0) codec.getOutputImage(output)?.use { onPicture(it.small(width, height, isFullRange), info.presentationTimeUs) }
            codec.releaseOutputBuffer(output, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    } finally {
        codec.release()
        file.release()
    }
}

/** Each pixel is the average of a grid of places, so that fine detail does not flicker. */
private fun Image.small(width: Int, height: Int, isFullRange: Boolean): IntArray {
    val area = cropRect
    val planes = planes
    // Reading arrays is many times faster than asking the buffer for each byte.
    val bytes = planes.map { plane -> plane.buffer.duplicate().let { ByteArray(it.remaining()).also(it::get) } }
    fun average(plane: Int, column: Int, row: Int, shrink: Int, grid: Int): Float {
        val source = bytes[plane]
        val rowStride = planes[plane].rowStride
        val pixelStride = planes[plane].pixelStride
        var sum = 0
        for (i in 0 until grid) for (j in 0 until grid) {
            val x = (area.left + (column * grid + i) * area.width() / (width * grid)) / shrink
            val y = (area.top + (row * grid + j) * area.height() / (height * grid)) / shrink
            sum += source[y * rowStride + x * pixelStride].toInt() and 0xFF
        }
        return sum / (grid * grid).toFloat()
    }
    return IntArray(width * height) {
        val stretch = if (isFullRange) 1f else 255f / 224
        val brightness = average(0, it % width, it / width, 1, 4)
        val luma = if (isFullRange) brightness else (brightness - 16) * 255 / 219
        val blue = (average(1, it % width, it / width, 2, 2) - 128) * stretch
        val red = (average(2, it % width, it / width, 2, 2) - 128) * stretch
        fun level(value: Float) = value.toInt().coerceIn(0, 255)
        Color.rgb(level(luma + 1.5748f * red), level(luma - 0.1873f * blue - 0.4681f * red), level(luma + 1.8556f * blue))
    }
}
