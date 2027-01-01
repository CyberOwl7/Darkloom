package app.darkloom.video

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/** Makes small videos and sounds for the tests, so that no one's own files are needed. */
@OptIn(UnstableApi::class)
internal class TestMedia(private val context: Context) : AutoCloseable {
    val folder = File(context.cacheDir, "video-test").apply { mkdirs() }

    override fun close() {
        folder.deleteRecursively()
    }

    fun edit(video: File): VideoEdit {
        val info = checkNotNull(VideoFiles(context).readVideo(Uri.fromFile(video)))
        return VideoEdit(listOf(info.clip.copy(id = 1)), info.width, info.height)
    }

    /** A video that shows each colour for one second, without sound. */
    fun source(width: Int, height: Int, vararg colours: Int): File {
        val items = colours.mapIndexed { i, colour ->
            val picture = File(folder, "colour-$width-$i-${System.nanoTime()}.png")
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
            picture.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(Uri.fromFile(picture)).setImageDurationMs(1_000).build(),
            ).setFrameRate(30).setDurationUs(1_000_000).build()
        }
        val out = File(folder, "source-${System.nanoTime()}.mp4")
        val done = CountDownLatch(1)
        var failure: Exception? = null
        Handler(Looper.getMainLooper()).post {
            Transformer.Builder(context).setUsePlatformDiagnostics(false)
                // The emulator's HEVC encoder cannot reach even this size, and Media3 then shrinks the picture.
                .setVideoMimeType(MimeTypes.VIDEO_H264).build().apply {
                addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) = done.countDown()

                    override fun onError(composition: Composition, result: ExportResult, exception: ExportException) {
                        failure = exception
                        done.countDown()
                    }
                })
                start(Composition.Builder(EditedMediaItemSequence.withVideoFrom(items)).build(), out.path)
            }
        }
        check(done.await(60, TimeUnit.SECONDS)) { "No test video was made" }
        failure?.let { throw it }
        return out
    }

    /** One second of sound. */
    fun music(): Music {
        val song = File(folder, "song.wav").apply { writeBytes(tone(seconds = 1)) }
        return checkNotNull(VideoFiles(context).readMusic(Uri.fromFile(song)))
    }

    /** A WAV file with a steady note. */
    private fun tone(seconds: Int): ByteArray {
        val rate = 44_100
        val bytes = rate * seconds * 2
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(bytes)
            for (i in 0 until rate * seconds) putShort((sin(2 * PI * 440 * i / rate) * 12_000).toInt().toShort())
        }.array()
    }
}
