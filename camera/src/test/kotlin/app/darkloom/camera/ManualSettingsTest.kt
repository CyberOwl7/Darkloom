package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class ManualSettingsTest {
    private val shutter = 100_000L..LONGEST_SHUTTER_NS

    @Test fun sliderEndsReachTheWholeRange() {
        assertEquals(shutter.first, shutterAt(0f, shutter))
        assertEquals(shutter.last, shutterAt(1f, shutter))
        assertEquals(50, isoAt(0f, 50..3200))
        assertEquals(3200, isoAt(1f, 50..3200))
    }

    @Test fun halfTheSliderIsHalfTheStops() = assertEquals(400, isoAt(0.5f, 50..3200))

    @Test fun positionUndoesValue() {
        val value = StopScale.toValue(0.3f, 100.0, 6400.0)
        assertEquals(0.3f, StopScale.toPosition(value, 100.0, 6400.0), 1e-4f)
    }

    @Test fun startingExposureStaysInsideTheLimits() {
        val limits = ManualLimits(iso = 100..800, shutterNs = shutter)
        assertEquals(
            ManualSettings.Exposure(800, shutter.last),
            limits.clamp(ManualSettings.Exposure(6400, 4_000_000_000)),
        )
    }

    @Test fun labels() {
        Locale.setDefault(Locale.US)
        assertEquals("1/250", shutterLabel(4_000_000))
        assertEquals("0.5s", shutterLabel(500_000_000))
        assertEquals("0.6x", zoomLabel(0.6f))
        assertEquals("2x", zoomLabel(2f))
        assertEquals("1:05", durationLabel(65_000_000_000))
        assertEquals("1:00:01", durationLabel(3_601_000_000_000))
    }

    @Test fun zoomStepsStayInsideTheCamerasRange() {
        assertEquals(listOf(0.5f, 1f, 2f, 5f), zoomSteps(0.5f, 8f))
        assertEquals(listOf(1f), zoomSteps(1f, 1f))
    }
}
