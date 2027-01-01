package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLookTest {
    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    /** A picture made of equal areas of these colours. */
    private fun look(vararg pixels: Int) = AutoLook.of(Scene.of(IntArray(100 * pixels.size) { pixels[it / 100] }))

    @Test fun measuresTonesAndColour() {
        val scene = Scene.of(IntArray(100) { if (it < 20) grey(0) else if (it < 90) grey(128) else grey(255) })
        assertEquals(0f, scene.darkest, 0f)
        assertEquals(128 / 255f, scene.middle, 0.001f)
        assertEquals(1f, scene.brightest, 0.001f)
        assertEquals(0.2f, scene.shadowShare, 0.001f)
        assertEquals(0.1f, scene.highlightShare, 0.001f)
        assertEquals(0f, scene.colourfulness, 0f)
    }

    @Test fun greyThingsGetNoColour() {
        val look = look(grey(40), grey(120), grey(240))
        assertEquals(0f, look.temperature, 0f)
        assertEquals(0f, look.vibrance, 0f)
    }

    @Test fun aNightSceneStaysDark() {
        val look = AutoLook.of(Scene.of(IntArray(100) { if (it < 95) rgb(6, 6, 9) else rgb(255, 220, 150) }))
        assertEquals(0f, look.exposure, 0f)
        assertEquals(0f, look.shadows, 0f)
    }

    @Test fun aDimSceneGetsBrighterButNothingNewTurnsWhite() {
        val look = look(grey(50), grey(80), grey(90), grey(200))
        assertTrue(look.exposure > 0.1f)
        assertTrue(LookMath.apply(grey(200), look.uniforms()) and 0xFF < 250)
        // White is already in this one, so only the shadows may open.
        val withSky = look(grey(20), grey(70), grey(80), grey(255), grey(255))
        assertTrue(withSky.exposure <= 0f)
        assertTrue(withSky.shadows > 0.1f && withSky.highlights < -0.1f)
    }

    @Test fun snowAndPaperStayBright() {
        val uniforms = look(grey(30), grey(225), grey(230), grey(235)).uniforms()
        assertTrue(LookMath.apply(grey(230), uniforms) and 0xFF >= 230)
    }

    @Test fun lamplightDoesNotGetYellower() {
        val day = look(rgb(70, 80, 95), rgb(120, 125, 130), rgb(200, 200, 205))
        val lamp = look(rgb(95, 80, 60), rgb(140, 120, 90), rgb(214, 199, 160))
        assertTrue(day.temperature > 0f && lamp.temperature < 0f)
        assertTrue(lamp.vibrance < day.vibrance)
    }

    @Test fun noisyShadowsAreLiftedLess() {
        val scene = Scene.of(intArrayOf(grey(20), grey(40), grey(80), grey(200)))
        assertEquals(AutoLook.of(scene), AutoLook.of(scene, iso = 100))
        assertTrue(AutoLook.of(scene, iso = 800).shadows < 0.5f * AutoLook.of(scene).shadows)
    }

    @Test fun theDarkestShadowsKeepTheirDetail() {
        val uniforms = look(grey(3), grey(80), grey(110), grey(230)).uniforms()
        assertTrue(LookMath.apply(grey(3), uniforms) and 0xFF > 0)
    }

    private fun brightened(stops: Float, vararg tones: Int): Scene = Scene.of(
        IntArray(100 * tones.size) {
            val light = LookMath.toLinear(tones[it / 100] / 255f) * Math.pow(2.0, stops.toDouble()).toFloat()
            grey((LookMath.toEncoded(light.coerceAtMost(1f)) * 255).toInt())
        },
    )

    private fun settled(vararg tones: Int, asked: Float = 0f): Float {
        var stops = 0f
        repeat(20) { stops = PlainLight.next(brightened(stops + asked, *tones), stops, asked) }
        // It must stay where it ends up, or the live picture would pump.
        assertEquals(stops, PlainLight.next(brightened(stops + asked, *tones), stops, asked), 0.05f)
        return stops
    }

    @Test fun aDarkPlainPictureIsBrightenedUpToItsHighlights() {
        val stops = settled(10, 40, 40, 157)
        assertTrue("$stops", stops in 1.1f..1.5f)
        assertEquals(0f, settled(30, 120, 130, 220), 0f)
    }

    @Test fun aTinyShakeOfAHalfDarkPictureChangesLittle() {
        fun stops(dark: Int) = PlainLight.next(Scene.of(IntArray(1000) { if (it < dark) grey(20) else grey(140) }), 0f)
        assertEquals(stops(490), stops(510), 0.2f)
    }

    @Test fun aVeryDarkPictureWithOneLitThingIsStillBrightened() {
        val stops = settled(8, 25, 25, 169)
        assertTrue("$stops", stops in 0.9f..1.2f)
    }

    @Test fun whiteAndNightStayAsTheyAre() {
        assertEquals(0f, settled(20, 60, 70, 255), 0f)
        assertEquals(0f, settled(2, 3, 3, 60), 0f)
    }

    @Test fun brightnessSetByHandIsNotUndone() {
        assertEquals(settled(10, 40, 40, 120), settled(10, 40, 40, 120, asked = 0.5f), 0.1f)
    }

    @Test fun choicesMadeByHandAreKept() {
        val scene = Scene.of(intArrayOf(rgb(90, 60, 30), rgb(60, 70, 90), rgb(90, 90, 100)))
        assertTrue(AutoLook.of(scene).exposure > 0f && AutoLook.of(scene).temperature > 0f)
        val kept = AutoLook.of(scene, keepExposure = true, keepWhite = true)
        assertEquals(0f, kept.exposure, 0f)
        assertEquals(0f, kept.temperature, 0f)
    }

    /** Whatever the scene, a brighter grey must stay brighter, or skies and skin show bands. */
    @Test fun tonesNeverChangePlaces() {
        for (dark in 0..200 step 40) for (middle in dark..255 step 30) for (bright in middle..255 step 30) {
            val uniforms = look(grey(dark), grey(middle), grey(middle), grey(bright)).uniforms()
            val out = (0..255).map { LookMath.apply(grey(it), uniforms) and 0xFF }
            assertEquals(out.sorted(), out)
        }
    }

    @Test fun blendingEndsAtTheNewLook() {
        val a = look(rgb(90, 60, 30), rgb(60, 70, 90))
        val b = look(rgb(200, 220, 255), rgb(240, 240, 240))
        assertEquals(a, AutoLook.blend(a, b, 0f))
        assertEquals(b.exposure, AutoLook.blend(a, b, 1f).exposure, 0.0001f)
    }
}
