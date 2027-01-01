package app.darkloom.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Framing
import app.darkloom.core.Look
import app.darkloom.core.LookMath
import app.darkloom.core.Scene
import app.darkloom.core.TestChart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PathCheckTest {
    private val check = PathCheck(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun photoMatchesReference() = expect("photo", check.photo(Look.TEST), PathCheck.PHOTO_LIMIT)

    /** The chart's patches are flat, so it cannot show one pixel getting its neighbour's colour. */
    @Test fun neighbouringPixelsDoNotMix() {
        val pixels = IntArray(64 * 64) { Color.rgb(it * 37 % 256, it * 101 % 256, it * 211 % 256) }
        val photo = Bitmap.createBitmap(pixels, 64, 64, Bitmap.Config.ARGB_8888)
        val result = PhotoRenderer().render(photo, Look.TEST)
        val uniforms = Look.TEST.uniforms()
        val worst = pixels.indices.maxOf { i ->
            TestChart.difference(LookMath.apply(pixels[i], uniforms), result.getPixel(i % 64, i / 64))
        }
        expect("uneven photo", worst, PathCheck.PHOTO_LIMIT)
    }

    @Test fun cameraMatchesReference() = expect("camera", check.camera(Look.TEST), PathCheck.CAMERA_LIMIT)

    @Test fun videoMatchesReference() = expect("video", check.video(Look.TEST), PathCheck.VIDEO_LIMIT)

    @Test fun cameraSampleShowsTheSceneBeforeTheLook() {
        val sample = check.cameraSample()
        val chart = TestChart.pixels().toSet()
        // Where two patches meet, a sample can be a mix of both.
        val matching = sample.count { pixel -> chart.any { TestChart.difference(it, pixel) <= 2 } }
        assertTrue("$matching of ${sample.size} match", matching > sample.size * 0.8)
        assertEquals(
            Scene.of(TestChart.pixels()).colourfulness, Scene.of(sample).colourfulness, 0.05f,
        )
    }

    /** Shows how much of the video error comes from the encoder rather than the look. */
    @Test fun unchangedVideoMatchesReference() =
        expect("video, neutral look", check.video(Look.NEUTRAL), PathCheck.VIDEO_LIMIT)

    @Test fun ultraHdrPhotoKeepsItsGainMap() {
        val photo = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        photo.eraseColor(Color.GRAY)
        photo.gainmap = Gainmap(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        assertNotNull(PhotoRenderer().render(photo, Look.TEST).gainmap)
    }

    /** Turns, mirrors and crops in one go, across tile joins, and compares every pixel. */
    @Test fun framingMovesEveryPixelExactly() {
        val w = 50
        val h = 40
        val pixels = IntArray(w * h) { Color.rgb(it % w * 5, it / w * 6, (it * 7) % 256) }
        val source = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        source.gainmap = Gainmap(Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888))
        // Mirrored after a turn, a pixel's column and row swap places. The crop drops the top fifth.
        val framing = Framing(turns = 1, flip = true, left = 0f, top = 0.2f, right = 0.5f, bottom = 1f)
        val result = PhotoRenderer(tileSize = 16).render(source, Look.NEUTRAL, framing)
        assertEquals(20 to 40, result.width to result.height)
        val gain = checkNotNull(result.gainmap).gainmapContents
        assertEquals(20 to 40, gain.width to gain.height)
        // Each colour tells where it came from, so a failure shows whether places or colours are wrong.
        val wrong = buildList {
            for (y in 0 until 40) for (x in 0 until 20) {
                val expected = pixels[x * w + (y + 10)]
                for ((name, picture) in listOf("picture" to result, "gain map" to gain)) {
                    val actual = picture.getPixel(x, y)
                    if (TestChart.difference(expected, actual) > 1) {
                        add("$name $x, $y: %08x instead of %08x".format(actual, expected))
                    }
                }
            }
        }
        assertTrue("${wrong.size} wrong: ${wrong.take(12)}", wrong.isEmpty())
    }

    @Test fun previewMatchesTheSavedPhoto() {
        val chart = Bitmap.createBitmap(TestChart.pixels(), TestChart.WIDTH, TestChart.HEIGHT, Bitmap.Config.ARGB_8888)
        val preview = PhotoPreview().use { it.render(chart, Look.TEST) }
        assertTrue(preview.sameAs(PhotoRenderer().render(chart, Look.TEST)))
    }

    @Test fun drawingOnAnUltraHdrPhotoStopsTheGlowThere() {
        val photo = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val contents = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        photo.gainmap = Gainmap(contents).apply {
            setRatioMin(0.5f, 0.5f, 0.5f)
            setRatioMax(8f, 8f, 8f)
        }
        photo.drawOnGainmap { canvas, colour ->
            canvas.drawRect(0f, 0f, 32f, 32f, Paint().apply { color = colour })
        }
        val result = checkNotNull(photo.gainmap)
        // Half to eight times is four doublings, and "no change" is one doubling up.
        assertEquals(64, Color.red(result.gainmapContents.getPixel(4, 4)))
        assertEquals(255, Color.red(result.gainmapContents.getPixel(12, 12)))
        assertEquals(8f, result.ratioMax[0])
    }

    private fun expect(path: String, error: Int, limit: Int) {
        Log.i("PathCheck", "$path: worst error $error/255, limit $limit")
        assertTrue("$path: worst error $error/255, limit $limit", error <= limit)
    }
}
