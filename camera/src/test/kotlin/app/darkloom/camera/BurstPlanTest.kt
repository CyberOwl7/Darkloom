package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstPlanTest {
    private val limits = ManualLimits(iso = 50..12_800, shutterNs = 10_000L..1_000_000_000L)

    private fun BurstPlan.light() = exposure.iso * (exposure.shutterNs / 1e9f)

    @Test fun aDarkSceneGetsLongerPicturesOfTheSameBrightness() {
        val light = 3_200 / 15f
        val plan = checkNotNull(BurstPlan.of(light, stops = 0f, zoom = 1f, limits))
        assertEquals(light, plan.light(), light * 0.01f)
        assertEquals(1_000_000_000L / 6, plan.exposure.shutterNs)
        assertEquals(8, plan.pictures)
    }

    @Test fun zoomingInShortensThem() {
        val near = checkNotNull(BurstPlan.of(200f, stops = 0f, zoom = 1f, limits))
        val far = checkNotNull(BurstPlan.of(200f, stops = 0f, zoom = 4f, limits))
        assertEquals(near.exposure.shutterNs / 4f, far.exposure.shutterNs.toFloat(), 10f)
        assertEquals(near.light(), far.light(), 2f)
        assertTrue(far.pictures > near.pictures)
    }

    @Test fun aCameraWithoutEnoughIsoStaysWithinItsLimits() {
        assertEquals(12_800, checkNotNull(BurstPlan.of(9_000f, stops = 0f, zoom = 1f, limits)).exposure.iso)
    }

    @Test fun aBrighterSceneIsNotOverexposed() {
        val plan = checkNotNull(BurstPlan.of(1f, stops = 0f, zoom = 1f, limits))
        assertEquals(1f, plan.light(), 0.02f)
        assertEquals(50, plan.exposure.iso)
    }

    @Test fun withoutManualExposureThereIsNoBurst() {
        assertNull(BurstPlan.of(200f, stops = 0f, zoom = 1f, ManualLimits()))
    }

    /** The Pixel's main camera in a room where automatic exposure reached its limit. */
    @Test fun aVeryDarkRoomGetsLongerPicturesAndMoreIso() {
        val pixel = ManualLimits(iso = 21..5_333, shutterNs = 26_345L..1_000_000_000L)
        val plan = checkNotNull(BurstPlan.of(221f, stops = 3.5f, zoom = 1f, pixel, boosts = 100..1_599))
        assertEquals(250_000_000L, plan.exposure.shutterNs)
        assertEquals(5_333, plan.exposure.iso)
        assertEquals(221f * 11.31f, plan.fullIso / 4f, 30f)
        assertEquals(7, plan.pictures)
    }

    @Test fun withoutABoostThePictureStaysDarker() {
        val plan = checkNotNull(BurstPlan.of(9_000f, stops = 2f, zoom = 1f, limits))
        assertEquals(100, plan.boost)
        assertEquals(12_800, plan.fullIso)
    }
}
