package app.darkloom.gallery

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.AnimatedPng
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The samples are made-up pictures: a white ball crosses a red, a green, a blue and a yellow one, 200 ms each. */
@RunWith(AndroidJUnit4::class)
class MovingPicturesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val added = ArrayList<MediaItem>()

    @After fun removeSamples() = added.forEach { resolver.delete(it.uri, null, null) }

    private fun add(sample: String, name: String, mimeType: String): MediaItem {
        val isVideo = mimeType.startsWith("video/")
        val folder = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (isVideo) "Movies/MovingTest" else "Pictures/MovingTest")
        }
        val uri = resolver.insert(folder, values)!!
        resolver.openOutputStream(uri)!!.use { instrumentation.context.assets.open(sample).copyTo(it) }
        return MediaItem(
            id = android.content.ContentUris.parseId(uri), isVideo, takenMs = 0, modifiedS = SystemClock.uptimeMillis(),
            durationMs = 0, folderId = 0, folderName = "", isFavourite = false, mimeType,
        ).also { added += it }
    }

    /** Plays [picture] for [ms] and names the colours seen in its corner, in order. */
    private fun watch(picture: Drawable, ms: Long): List<String> {
        val main = Handler(Looper.getMainLooper())
        val callback = object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) = Unit
            override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
                main.postAtTime(what, who, `when`)
            }
            override fun unscheduleDrawable(who: Drawable, what: Runnable) = main.removeCallbacks(what, who)
        }
        picture.callback = callback
        val seen = ArrayList<String>()
        instrumentation.runOnMainSync { (picture as Animatable).start() }
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.runOnMainSync {
                val drawn = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
                picture.setBounds(0, 0, 160, 120)
                picture.draw(Canvas(drawn))
                val name = nameOf(drawn.getPixel(150, 10))
                if (name != null && name != seen.lastOrNull()) seen += name
            }
            Thread.sleep(20)
        }
        instrumentation.runOnMainSync { (picture as Animatable).stop() }
        (picture as? Closeable)?.close()
        return seen
    }

    private fun nameOf(colour: Int): String? {
        if (Color.alpha(colour) == 0) return null
        val known = mapOf("red" to 0xC03030, "green" to 0x30A040, "blue" to 0x3050C0, "yellow" to 0xC0A030)
        return known.minBy { (_, it) ->
            abs(Color.red(it) - Color.red(colour)) + abs(Color.green(it) - Color.green(colour)) + abs(Color.blue(it) - Color.blue(colour))
        }.key
    }

    private fun moves(sample: String, name: String, mimeType: String) {
        val picture = openMovingPicture(resolver, add(sample, name, mimeType), 640)
        assertNotNull("$sample was taken for a still picture", picture)
        val seen = watch(picture!!, 2_000)
        assertTrue("$sample showed $seen", seen.zipWithNext().containsAll(listOf("red" to "green", "green" to "blue", "blue" to "yellow", "yellow" to "red")))
    }

    @Test fun gifMoves() = moves("moving.gif", "moving.gif", "image/gif")
    @Test fun webpMoves() = moves("moving.webp", "moving.webp", "image/webp")
    @Test fun pngMoves() = moves("moving.png", "moving.png", "image/png")
    @Test fun avifMoves() = moves("moving.avif", "moving.avif", "image/avif")
    @Test fun heifMoves() = moves("moving.heif", "moving.heif", "image/heif")
    @Test fun aGifWithTheWrongEndingMoves() = moves("moving.gif", "moving.jpg", "image/jpeg")

    @Test fun stillPicturesStayStill() {
        for ((name, type) in listOf("still.gif" to "gif", "still.webp" to "webp", "still.png" to "png", "still.avif" to "avif")) {
            assertNull(name, openMovingPicture(resolver, add(name, name, "image/$type"), 640))
        }
    }

    /** The expected frames are FFmpeg's. */
    @Test fun everyWayToPutPngFramesTogetherIsRight() {
        for (kind in listOf("00", "01", "10", "11", "20", "21")) {
            val file = File(context.cacheDir, "apng-$kind.png")
            val assets = instrumentation.context.assets
            file.outputStream().use { assets.open("apng-$kind.png").copyTo(it) }
            val options = BitmapFactory.Options().apply { inPremultiplied = true }
            val expected = assets.open("expected-$kind.png").use { BitmapFactory.decodeStream(it, null, options)!! }
            val stream = FileInputStream(file)
            val png = AnimatedPng.read(stream.channel)!!
            assertEquals(expected.width / png.width, png.frames.size)
            val picture = AnimatedPngDrawable(png, stream, 640)
            for (i in png.frames.indices) {
                val (frame, _) = picture.paintNext()
                for (y in 0 until png.height) for (x in 0 until png.width) {
                    val a = frame.getPixel(x, y)
                    val b = expected.getPixel(i * png.width + x, y)
                    val off = maxOf(
                        abs(Color.alpha(a) - Color.alpha(b)), abs(Color.red(a) * Color.alpha(a) - Color.red(b) * Color.alpha(b)) / 255,
                        abs(Color.green(a) * Color.alpha(a) - Color.green(b) * Color.alpha(b)) / 255,
                        abs(Color.blue(a) * Color.alpha(a) - Color.blue(b) * Color.alpha(b)) / 255,
                    )
                    assertTrue("$kind, frame $i at $x, $y: ${Integer.toHexString(a)}, not ${Integer.toHexString(b)}", off <= 3)
                }
            }
            picture.close()
            file.delete()
        }
    }

    @Test fun aVideoShowsItsMomentsAndKeepsThem() = runBlocking {
        val video = add("moving.mp4", "moving.mp4", "video/mp4")
        val kept = File(context.cacheDir, "video-moments/${video.id}-${video.modifiedS}.webp")
        assertNotNull(VideoMoments.open(context, video, store = false))
        assertTrue("Moments of a private video were stored", !kept.exists())
        assertNotNull(VideoMoments.open(context, video, store = true))
        assertTrue(kept.exists())
        val strip = BitmapFactory.decodeFile(kept.path)
        val middles = (0 until VideoMoments.COUNT).map { i ->
            Bitmap.createScaledBitmap(Bitmap.createBitmap(strip, 0, i * strip.width, strip.width, strip.width), 16, 16, true)
        }
        // The test picture counts up and has things moving through it, so no two moments are the same.
        for ((a, b) in middles.zipWithNext()) assertTrue(!a.sameAs(b))
        VideoMoments.forgetOthers(context, listOf(video))
        assertTrue(kept.exists())
        VideoMoments.forgetOthers(context, emptyList())
        assertTrue(!kept.exists())
    }
}
