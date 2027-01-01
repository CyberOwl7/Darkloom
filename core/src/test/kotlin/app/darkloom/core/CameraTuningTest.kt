package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraTuningTest {
    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    private val scene = Scene.of(intArrayOf(grey(50), grey(80), grey(90), grey(150)))
    private val colourful = Scene.of(intArrayOf((0xFF shl 24) or 0x465A78, (0xFF shl 24) or 0x788CA0, grey(150)))

    @Test fun aTunedPhoneIsFoundHoweverItsMakerIsWritten() {
        assertEquals("Pixel 10 Pro", CameraTuning.of("Google", "blazer").phone)
        assertEquals("Pixel 10 Pro", CameraTuning.of("google", "Blazer").phone)
    }

    @Test fun anyOtherPhoneGetsTheGeneralSettings() {
        assertEquals(CameraTuning.GENERAL, CameraTuning.of("motorola", "unknown"))
        assertEquals(CameraTuning.GENERAL, CameraTuning.of("someone", "blazer"))
        assertNull(CameraTuning.GENERAL.phone)
    }

    @Test fun brightnessFollowsTheTuning() {
        val darker = CameraTuning(naturalMiddle = 0.4f, enhancedMiddle = 0.4f)
        assertTrue(PlainLight.next(scene, 0f, tuning = darker) < PlainLight.next(scene, 0f))
        assertTrue(AutoLook.of(scene, tuning = darker).exposure < AutoLook.of(scene).exposure)
    }

    @Test fun colourFollowsTheTuningUnlessSetByHand() {
        val tuning = CameraTuning(enhancedTemperature = -0.1f, enhancedTint = 0.05f, enhancedColour = 0.5f)
        val general = AutoLook.of(colourful)
        val tuned = AutoLook.of(colourful, tuning = tuning)
        assertEquals(general.temperature - 0.1f, tuned.temperature, 0.0001f)
        assertEquals(0.05f, tuned.tint, 0.0001f)
        assertTrue(general.vibrance > 0f)
        assertEquals(general.vibrance / 2, tuned.vibrance, 0.0001f)
        assertEquals("The live picture too", 0.05f, AutoLook.blend(general, tuned, 1f).tint, 0.0001f)
        val byHand = AutoLook.of(colourful, keepWhite = true, tuning = tuning)
        assertEquals(0f, byHand.temperature, 0f)
        assertEquals(0f, byHand.tint, 0f)
    }
}
