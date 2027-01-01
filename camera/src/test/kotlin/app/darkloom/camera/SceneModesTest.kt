package app.darkloom.camera

import app.darkloom.core.CameraTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneModesTest {
    private fun lens(id: String, zoom: Float, closestFocus: Float, measuresFocus: Boolean = true) =
        Lens(setOf(id), id, zoom, 24, 1.7f, 50, closestFocus, isSteadied = false, measuresFocus = measuresFocus)

    // The distances a Pixel 10 Pro reports: 2 cm, 10.5 cm and 30 cm.
    private val wide = lens("3", 0.51f, 50f)
    private val main = lens("2", 1f, 9.52f)
    private val telephoto = lens("4", 4.5f, 3.33f)
    private val closeUp = checkNotNull(CloseUp.of(listOf(wide, main, telephoto)))

    private fun light(iso: Int, shutterNs: Long) = sceneLight(ManualSettings.Exposure(iso, shutterNs), 1.68f)

    @Test fun lightIsMeasuredFromTheExposure() {
        assertEquals(0f, sceneLight(ManualSettings.Exposure(100, 1_000_000_000), 1f), 0.01f)
        assertEquals(false, looksDark(light(iso = 50, shutterNs = 1_000_000), CameraTuning.GENERAL))
        assertEquals(false, looksDark(light(iso = 400, shutterNs = 16_666_667), CameraTuning.GENERAL))
        assertEquals(true, looksDark(light(iso = 3200, shutterNs = 66_666_667), CameraTuning.GENERAL))
        assertNull(looksDark(3f, CameraTuning.GENERAL))
    }

    @Test fun onlyALensThatFocusesCloserIsUsedForCloseUps() {
        assertEquals(wide, closeUp.to)
        assertEquals(main, closeUp.from)
        assertNull(CloseUp.of(listOf(main)))
        assertNull("A fixed focus", CloseUp.of(listOf(lens("3", 0.5f, 0f), main)))
        assertNull("Hardly closer", CloseUp.of(listOf(lens("3", 0.5f, 10f), main)))
        assertNull("Distances mean nothing", CloseUp.of(listOf(lens("3", 0.5f, 50f, measuresFocus = false), main)))
        assertNotNull(CloseUp.of(listOf(wide, main)))
    }

    @Test fun theOtherLensIsOnlyReachedByZoomingOut() {
        assertTrue(closeUp.zoom < main.zoom)
        assertTrue(closeUp.zoom in closeUp.zooms)
        assertEquals("1x", zoomLabel(closeUp.zoom))
    }

    @Test fun closeUpsBeginNearerThanTheyEnd() {
        assertEquals(true, closeUp.isClose(main, 9f, 1f, isOn = false))
        assertEquals(false, closeUp.isClose(main, 6.5f, 1f, isOn = false))
        assertEquals(true, closeUp.isClose(wide, 6.5f, 0.985f, isOn = true))
        assertEquals(false, closeUp.isClose(wide, 4f, 0.985f, isOn = true))
        assertNull("The lens has not changed yet", closeUp.isClose(main, 4f, 1f, isOn = true))
        assertEquals("Zoomed in", false, closeUp.isClose(main, 9f, 2f, isOn = false))
        assertEquals("Another lens", false, closeUp.isClose(telephoto, 3.3f, 5f, isOn = false))
    }

    @Test fun aTunedPhoneUsesItsOwnLimits() {
        val tuning = CameraTuning(darkBelow = 4f, brightAbove = 5f, closeFrom = 0.7f, closeUntil = 0.5f)
        assertEquals(true, looksDark(3.7f, tuning))
        assertEquals(false, looksDark(3.7f, CameraTuning.GENERAL))
        val tuned = checkNotNull(CloseUp.of(listOf(wide, main), tuning))
        assertEquals(true, tuned.isClose(main, 7f, 1f, isOn = false))
        assertEquals(false, closeUp.isClose(main, 7f, 1f, isOn = false))
    }

    @Test fun aShortChangeIsIgnored() {
        val answer = SteadyAnswer(onMs = 600, offMs = 1_000)
        assertFalse(answer.update(true, 0))
        assertFalse(answer.update(false, 300))
        assertFalse(answer.update(true, 400))
        assertFalse(answer.update(true, 900))
        assertTrue(answer.update(true, 1_000))
        assertTrue(answer.update(false, 1_100))
        assertTrue(answer.update(null, 1_500))
        assertTrue(answer.update(false, 2_200))
        assertFalse(answer.update(false, 3_200))
    }
}
