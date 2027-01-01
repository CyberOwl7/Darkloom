package app.darkloom.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.annotation.OptIn
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import app.darkloom.core.Look
import app.darkloom.core.TestChart
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Sends the same colour chart through each real render path and measures how far the result is from
 * the CPU reference. The automated tests and the app's own check both use this, because phone GPUs
 * and video encoders differ from an emulator's. Call it from a background thread.
 */
class PathCheck(private val context: Context) {

    /** Largest channel error, from 0 (identical) to 255. */
    data class Result(val photo: Int, val camera: Int, val video: Int) {
        val passed get() = photo <= PHOTO_LIMIT && camera <= CAMERA_LIMIT && video <= VIDEO_LIMIT
    }

    fun run(look: Look = Look.TEST) = Result(photo(look), camera(look), video(look))

    /** Uses small, uneven tiles so that joins between tiles are tested too. */
    fun photo(look: Look): Int =
        TestChart.worstError(PhotoRenderer(tileSize = 150).render(chart(), look).toPixels(), look)

    /** Draws the chart where a camera would, then reads back what the preview would show. */
    fun camera(look: Look): Int = camera(look) {}

    /** The small copy of a camera frame that automatic looks are chosen from. */
    internal fun cameraSample(): IntArray {
        var sample = IntArray(0)
        // A strong look on screen must not reach the sample.
        camera(Look.TEST) {
            it.sample()
            sample = checkNotNull(it.sample())
        }
        return sample
    }

    private fun camera(look: Look, afterFrame: (LiveRenderer.Input) -> Unit): Int {
        val thread = HandlerThread("PathCheck").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(
            TestChart.WIDTH, TestChart.HEIGHT, PixelFormat.RGBA_8888, 2,
            HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val drawn = CountDownLatch(1)
        var failure: Throwable? = null
        var cleanUp = {}
        handler.post {
            try {
                val renderer = LiveRenderer { look }
                val input = renderer.Input(TestChart.WIDTH, TestChart.HEIGHT)
                cleanUp = {
                    input.release()
                    renderer.close()
                }
                renderer.addOutput(this, reader.surface, TestChart.WIDTH, TestChart.HEIGHT)
                input.texture.setOnFrameAvailableListener({
                    try {
                        input.drawFrame()
                        afterFrame(input)
                    } catch (e: Exception) {
                        failure = e
                    }
                    drawn.countDown()
                }, handler)
                val canvas = input.surface.lockCanvas(null)
                canvas.drawBitmap(chart(), 0f, 0f, null)
                input.surface.unlockCanvasAndPost(canvas)
            } catch (e: Exception) {
                failure = e
                drawn.countDown()
            }
        }
        try {
            check(drawn.await(20, TimeUnit.SECONDS)) { "No camera frame arrived" }
            failure?.let { throw it }
            return TestChart.worstError(readImage(reader), look)
        } finally {
            handler.post { cleanUp() }
            thread.quitSafely()
            thread.join(5_000)
            reader.close()
        }
    }

    /** Exports the chart as a one second video through Media3, then decodes a frame of it. */
    @OptIn(UnstableApi::class)
    fun video(look: Look): Int {
        val input = File(context.cacheDir, "path-check.png")
        val output = File(context.cacheDir, "path-check.mp4")
        input.outputStream().use { chart().compress(Bitmap.CompressFormat.PNG, 100, it) }
        val item = EditedMediaItem.Builder(
            MediaItem.Builder().setUri(Uri.fromFile(input)).setImageDurationMs(1_000).build(),
        )
            .setFrameRate(30)
            .setEffects(Effects(emptyList(), listOf(LookVideoEffect(look))))
            .build()

        val finished = CountDownLatch(1)
        var failure: Throwable? = null
        Handler(Looper.getMainLooper()).post {
            try {
                Transformer.Builder(context)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) =
                            finished.countDown()

                        override fun onError(
                            composition: Composition,
                            result: ExportResult,
                            exception: ExportException,
                        ) {
                            failure = exception
                            finished.countDown()
                        }
                    })
                    .build()
                    .start(item, output.path)
            } catch (e: Exception) {
                failure = e
                finished.countDown()
            }
        }
        try {
            check(finished.await(90, TimeUnit.SECONDS)) { "The export did not finish" }
            failure?.let { throw it }
            val frame = MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(output.path)
                checkNotNull(
                    retriever.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST),
                ) { "The exported video has no readable frame" }
            }
            check(frame.width == TestChart.WIDTH && frame.height == TestChart.HEIGHT) {
                "Exported at ${frame.width}x${frame.height}"
            }
            return TestChart.worstError(frame.toPixels(), look)
        } finally {
            input.delete()
            output.delete()
        }
    }

    private fun readImage(reader: ImageReader): IntArray {
        repeat(100) {
            reader.acquireLatestImage()?.use { image ->
                val plane = image.planes[0]
                val bytes = plane.buffer
                return IntArray(TestChart.WIDTH * TestChart.HEIGHT) { i ->
                    val at = i / TestChart.WIDTH * plane.rowStride +
                        i % TestChart.WIDTH * plane.pixelStride
                    val channel = { offset: Int -> bytes.get(at + offset).toInt() and 0xFF }
                    (channel(3) shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
                }
            }
            Thread.sleep(20)
        }
        error("The preview produced no picture")
    }

    private fun chart(): Bitmap = Bitmap.createBitmap(
        TestChart.pixels(), TestChart.WIDTH, TestChart.HEIGHT, Bitmap.Config.ARGB_8888,
    )

    private fun Bitmap.toPixels() =
        IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    companion object {
        const val PHOTO_LIMIT = 2
        const val CAMERA_LIMIT = 2

        /** Looser because video stores colour in a compressed, limited-range form. */
        const val VIDEO_LIMIT = 8
    }
}
