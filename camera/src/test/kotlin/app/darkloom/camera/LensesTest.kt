package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2

class LensesTest {
    private fun sensor(id: String, focal: Float, aperture: Float, width: Float, height: Float, megapixels: Int) =
        Sensor(id, focal, aperture, width, height, megapixels * 1_000_000L, closestFocus = 5f, isSteadied = false)

    // What a Pixel 10 Pro reports for its back camera, which lists each lens twice.
    private val main = sensor("2", 6.9f, 1.68f, 9.792f, 7.373f, 50)
    private val pixel = listOf(
        main,
        sensor("5", 6.9f, 1.68f, 4.896f, 3.686f, 50),
        sensor("4", 17.906f, 2.8f, 5.645f, 4.234f, 12),
        sensor("6", 17.906f, 2.8f, 2.822f, 2.117f, 49),
        sensor("3", 2.02f, 1.7f, 5.645f, 4.234f, 12),
        sensor("9", 2.02f, 1.7f, 2.822f, 2.117f, 49),
    )

    @Test fun camerasBehindTheSameGlassAreOneLens() {
        Locale.setDefault(Locale.US)
        val lenses = lensesOf(pixel, main)
        assertEquals(
            listOf("Ultra-wide, 12 mm, f/1.7, 49 MP", "Main, 24 mm, f/1.7, 50 MP", "Telephoto, 110 mm, f/2.8, 49 MP"),
            lenses.map { it.label },
        )
        assertEquals(listOf(setOf("3", "9"), setOf("2", "5"), setOf("4", "6")), lenses.map { it.ids })
        assertEquals(0.51f, lenses[0].zoom, 0.01f)
        assertEquals(4.5f, lenses[2].zoom, 0.05f)
    }

    @Test fun exposureByHandKeepsItsLightThroughAnotherLens() {
        val (_, main, telephoto) = lensesOf(pixel, main)
        val limits = ManualLimits(iso = 21..5333, shutterNs = 1L..1_000_000_000L)
        val exposure = ManualSettings.Exposure(iso = 100, shutterNs = 10_000_000)
        assertEquals(exposure.copy(iso = 278), limits.sameLight(exposure, main, telephoto))
        assertEquals(exposure, limits.sameLight(exposure, main, main))
        assertEquals(5333, limits.sameLight(exposure.copy(iso = 4000), main, telephoto).iso)
    }

    @Test fun onlyAZoomThatReachesAnotherLensIsPreparedForIt() {
        val lenses = lensesOf(pixel, main)
        val (wide, standard, telephoto) = lenses
        assertTrue(mayChangeLens(0.5f, 1f, wide, lenses))
        assertTrue(mayChangeLens(1f, 5f, standard, lenses))
        assertTrue(mayChangeLens(5f, 2f, telephoto, lenses))
        assertTrue(mayChangeLens(1f, 0.5f, standard, lenses))
        assertFalse(mayChangeLens(1f, 2f, standard, lenses))
        assertFalse(mayChangeLens(3f, 2f, standard, lenses))
        assertFalse(mayChangeLens(5f, 10f, telephoto, lenses))
    }

    @Test fun rawUsesALensThatShowsAtLeastTheWantedView() {
        val lenses = lensesOf(pixel, main)
        fun idAt(zoom: Float) = lensAt(zoom, lenses)?.mainId
        assertEquals(listOf("3", "3", "2", "2", "4", "4"), listOf(0.5f, 0.9f, 1f, 4.3f, lenses[2].zoom, 20f).map(::idAt))
    }

    @Test fun zoomButtonsFollowTheLenses() {
        assertEquals(listOf(0.5f, 1f, 2f, 5f, 10f), zoomSteps(0.5f, 30f, lensesOf(pixel, main)))
        val threeTimes = lensesOf(listOf(main, sensor("4", 20.7f, 2f, 9.792f, 7.373f, 12)), main)
        assertEquals(listOf(1f, 2f, 3f, 10f), zoomSteps(1f, 20f, threeTimes))
    }

    @Test fun zoomButtonsStayInsideTheCamerasRange() {
        assertEquals(listOf(0.5f, 1f, 2f, 5f), zoomSteps(0.5f, 8f))
        assertEquals(listOf(1f), zoomSteps(1f, 1f))
    }

    @Test fun aGlideArrivesWithoutJumpsOrOvershoot() {
        val glide = ZoomGlide(0.5f)
        var before = glide.ratio
        var steps = 0
        do {
            val isMoving = glide.move(5f, ZoomGlide.BUTTON_RECORDING, 1 / 30f)
            assertTrue("It went back or too far", glide.ratio in before..5.001f)
            assertTrue("It jumped", log2(glide.ratio / before) < 0.2f)
            before = glide.ratio
            steps++
        } while (isMoving)
        assertEquals(5f, glide.ratio, 0.001f)
        assertTrue("It took $steps pictures", steps in 45..120)
    }

    @Test fun turningBackHalfwayIsSmooth() {
        val glide = ZoomGlide(1f)
        repeat(8) { glide.move(5f, ZoomGlide.BUTTON_RECORDING, 1 / 30f) }
        val fastest = ZoomGlide(1f).let { other ->
            var last = 1f
            (1..30).maxOf { other.move(5f, ZoomGlide.BUTTON_RECORDING, 1 / 30f); (log2(other.ratio / last)).also { last = other.ratio } }
        }
        val before = glide.ratio
        glide.move(1f, ZoomGlide.BUTTON_RECORDING, 1 / 30f)
        assertTrue("It jumped back", abs(log2(glide.ratio / before)) <= fastest)
        while (glide.move(1f, ZoomGlide.BUTTON_RECORDING, 1 / 30f)) Unit
        assertEquals(1f, glide.ratio, 0.001f)
    }
}
