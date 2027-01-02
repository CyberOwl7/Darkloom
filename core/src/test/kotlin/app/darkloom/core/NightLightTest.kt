package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightLightTest {
    private val tuning = CameraTuning.GENERAL

    private fun stops(middle: Float, brightest: Float, asked: Float = 0f) =
        NightLight.stops(Scene(0f, middle, brightest, 0f, 0f, 0f), asked, tuning)

    /** Measured on a phone whose own night mode used 3.6 stops more than its automatic exposure. */
    @Test fun aVeryDarkRoomGetsMuchMoreLight() = assertEquals(3.5f, stops(middle = 0.0537f, brightest = 0.1373f), 0.3f)

    @Test fun aLampKeepsTheRestFromGettingTooBright() {
        assertTrue(stops(middle = 0.05f, brightest = 0.45f) < 2f)
        assertTrue(stops(middle = 0.05f, brightest = 0.95f) < 0f)
    }

    @Test fun whatIsBrightEnoughStays() = assertEquals(0f, stops(tuning.nightMiddle, 0.5f), 0.01f)

    @Test fun theUsersWishComesOnTop() = assertEquals(1f, stops(tuning.nightMiddle, 0.5f, asked = 1f), 0.01f)
}
