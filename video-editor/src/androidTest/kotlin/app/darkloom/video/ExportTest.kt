package app.darkloom.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Look
import app.darkloom.core.LookMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Exports real edits of small videos made here, and looks at the frames that come out. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
@RunWith(AndroidJUnit4::class)
class ExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "export-test").apply { mkdirs() }

    @After fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test fun clipsAreCutMovedAndSpedUp() {
        val video = source(640, 360, RED, GREEN, BLUE)
        val edit = edit(video)
            .split(2_000) // red and green, then blue
            .let { it.move(it.clips[1].id, -1) }
            .let { it.trimStart(1, 500) }
            .let { it.change(1) { clip -> clip.copy(speed = 1.5f) } }
        // Blue for 1 s, then red from 0.5 s and green, at 1.5 times the speed, for another 1 s.
        assertEquals(2_000, edit.durationMs)
        val out = export(edit)
        assertEquals(2_000f, length(out).toFloat(), 120f)
        // Compared with an export that changes nothing. The emulator's decoder shifts strong colours before Darkloom
        // gets the frame, and this test is about which picture shows when. PathCheck in `engine` tests the colours.
        val plain = export(edit(video))
        assertColour(centre(frame(plain, 2_500)), frame(out, 500))
        assertColour(centre(frame(plain, 500)), frame(out, 1_150))
        assertColour(centre(frame(plain, 1_500)), frame(out, 1_700))
    }

    @Test fun eachClipHasItsOwnLook() {
        val edit = edit(source(640, 360, GREY, GREY)).split(1_000).change(1) { it.copy(look = Look.TEST) }
        val out = export(edit)
        assertColour(LookMath.apply(GREY, Look.TEST.uniforms()), frame(out, 500))
        assertColour(GREY, frame(out, 1_500))
    }

    @Test fun aClipOfAnotherShapeGetsBlackBars() {
        val tall = VideoFiles(context).readVideo(Uri.fromFile(source(360, 640, GREY)))!!
        // A look that brightens black must not touch the bars.
        val edit = edit(source(640, 360, RED))
            .add(listOf(tall.clip.copy(look = Look(contrast = -0.8f))))
        val picture = frame(export(edit), 1_500)
        assertEquals(640 to 360, picture.width to picture.height)
        assertClose(Color.BLACK, picture.getPixel(20, 180))
        assertTrue(Color.red(picture.getPixel(320, 180)) > 60)
    }

    @Test fun captionsAreDrawnAsInThePreview() {
        val edit = edit(source(640, 360, GREY, GREY, GREY))
            .addCaption(Caption("Darkloom Ág", x = 0.3f, y = 0.3f, size = 0.2f, degrees = 20f, colour = Color.YELLOW), 1_000)
            .let { it.changeCaption(it.captions.last().id) { caption -> caption.copy(endMs = 2_000) } }
            .addCaption(Caption("box", x = 0.7f, y = 0.8f, size = 0.15f, box = true), 1_000)
            .addCaption(Caption("🔥", x = 0.8f, y = 0.3f, size = 0.3f, sticker = true), 1_000)
        val out = export(edit)
        assertColour(GREY, frame(out, 500))
        for (time in listOf(1_500L, 2_500L)) {
            val expected = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
            expected.eraseColor(GREY)
            CaptionPainter.draw(Canvas(expected), edit.captionsAt(time), 640, 360)
            assertSimilar("captions at $time ms", expected, frame(out, time))
        }
    }

    @Test fun musicRepeatsUnderASilentVideo() {
        val song = File(folder, "song.wav").apply { writeBytes(tone(seconds = 1)) }
        val music = VideoFiles(context).readMusic(Uri.fromFile(song))!!
        val out = export(edit(source(640, 360, RED, GREEN, BLUE)).copy(music = music))
        assertEquals("yes", read(out) { it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) })
        assertEquals(3_000f, length(out).toFloat(), 150f)
    }

    /** The promise of the editor: what the screen shows is what the saved copy holds. */
    @Test fun thePreviewMatchesTheExport() {
        val edit = edit(source(640, 360, RED, GREY, BLUE)).split(1_500)
            .let { it.move(it.clips[1].id, -1) }
            .let { it.change(it.clips[1].id) { clip -> clip.copy(look = Look.TEST, speed = 0.5f) } }
        val out = export(edit)
        for (time in listOf(200L, 1_000L, 2_000L, 4_200L)) {
            assertSimilar("preview at $time ms", frame(out, time), preview(edit, time))
        }
    }

    @Test fun anEditSurvivesBeingClosed() {
        val files = VideoFiles(context)
        val video = source(640, 360, RED, GREEN)
        val original = Uri.fromFile(video)
        val edit = edit(video).split(1_000).add(listOf(Clip("file:///gone.mp4", 1_000)))
        files.save(original, edit)
        // The missing clip is left out, and the rest opens as it was.
        assertEquals(edit.remove(edit.clips.last().id), files.load(original))
    }

    // Help

    private fun edit(video: File): VideoEdit {
        val info = checkNotNull(VideoFiles(context).readVideo(Uri.fromFile(video)))
        return VideoEdit(listOf(info.clip.copy(id = 1)), info.width, info.height)
    }

    private fun export(edit: VideoEdit): File =
        File(folder, "out-${System.nanoTime()}.mp4").also {
            runBlocking { Exporter.write(context, edit, it) }
        }

    /** A video that shows each colour for one second, without sound. */
    private fun source(width: Int, height: Int, vararg colours: Int): File {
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
        onMain {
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

    /** Runs the editor's own preview player into memory and returns what it shows at [timeMs]. */
    private fun preview(edit: VideoEdit, timeMs: Long): Bitmap {
        val reader = ImageReader.newInstance(
            edit.width, edit.height, PixelFormat.RGBA_8888, 3,
            HardwareBuffer.USAGE_CPU_READ_OFTEN or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        var failure: PlaybackException? = null
        val ready = CountDownLatch(1)
        lateinit var player: CompositionPlayer
        onMain {
            player = CompositionPlayer.Builder(context).experimentalSetEnableReplayableCache(true).build()
            player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() = ready.countDown()

                override fun onPlayerError(error: PlaybackException) {
                    failure = error
                    ready.countDown()
                }
            })
            player.setVideoSurface(reader.surface, Size(edit.width, edit.height))
            player.setComposition(edit.toComposition(withCaptions = false), timeMs)
            player.prepare()
        }
        try {
            check(ready.await(30, TimeUnit.SECONDS)) { "The preview showed nothing" }
            failure?.let { throw it }
            repeat(100) {
                reader.acquireLatestImage()?.use { image ->
                    val plane = image.planes[0]
                    val wide = Bitmap.createBitmap(plane.rowStride / 4, edit.height, Bitmap.Config.ARGB_8888)
                    wide.copyPixelsFromBuffer(plane.buffer)
                    return Bitmap.createBitmap(wide, 0, 0, edit.width, edit.height)
                }
                Thread.sleep(20)
            }
            error("The preview gave no picture")
        } finally {
            onMain { player.release() }
            reader.close()
        }
    }

    private fun onMain(block: () -> Unit) = runBlocking { withContext(Dispatchers.Main) { block() } }

    private fun <T> read(video: File, block: (MediaMetadataRetriever) -> T): T =
        MediaMetadataRetriever().use {
            it.setDataSource(video.path)
            block(it)
        }

    private fun length(video: File): Long =
        read(video) { it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong() }

    private fun frame(video: File, timeMs: Long): Bitmap =
        read(video) { checkNotNull(it.getFrameAtTime(timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)) }

    private fun assertColour(expected: Int, picture: Bitmap) =
        assertClose(expected, centre(picture))

    private fun centre(picture: Bitmap): Int = picture.getPixel(picture.width / 2, picture.height / 2)

    private fun assertClose(expected: Int, actual: Int) = assertTrue(
        "Expected ${Integer.toHexString(expected)}, got ${Integer.toHexString(actual)}",
        channels(expected).zip(channels(actual)).all { (a, b) -> abs(a - b) <= 12 },
    )

    /**
     * Video blurs sharp edges, so this compares the average difference and not the worst. Emulators measure up to
     * 3.0 from encoding alone. A missing look or caption measures far more.
     */
    private fun assertSimilar(name: String, expected: Bitmap, actual: Bitmap) {
        assertEquals(expected.width to expected.height, actual.width to actual.height)
        var sum = 0L
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            sum += channels(expected.getPixel(x, y)).zip(channels(actual.getPixel(x, y))).sumOf { (a, b) -> abs(a - b) }
        }
        val average = sum / (3.0 * expected.width * expected.height)
        Log.i("ExportTest", "$name: average error $average/255")
        assertTrue("$name: average error $average/255", average <= 4.0)
    }

    private fun channels(colour: Int) = listOf(Color.red(colour), Color.green(colour), Color.blue(colour))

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

    private companion object {
        val RED = Color.rgb(200, 40, 40)
        val GREEN = Color.rgb(40, 180, 60)
        val BLUE = Color.rgb(40, 60, 200)
        val GREY = Color.rgb(120, 120, 120)
    }
}
