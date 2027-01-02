package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class HoldingTest {
    private fun tilt(roll: Float = 0f, lean: Float = 0f) = Tilt(0, roll, lean, 0f, 0f)

    /** What the sensors say when the phone is turned clockwise by [degrees]. */
    private fun turned(degrees: Float) = Tilt.of(Vec3(-sin(degrees.toRadians()), cos(degrees.toRadians()), 0f) * 9.81f)

    @Test fun anglesComeFromWhereUpIs() {
        assertEquals(0f, turned(0f).roll, 0.01f)
        assertEquals(5f, turned(5f).roll, 0.01f)
        assertEquals(-5f, turned(-5f).roll, 0.01f)
        // Lying on a table, the screen looks up.
        val flat = Tilt.of(Vec3(0.02f, 0f, 1f))
        assertEquals(90f, flat.lean, 2f)
        assertTrue(flat.isFlat)
        assertEquals(1.15f, flat.right, 0.01f)
        assertEquals(1.15f, flat.fromFlat, 0.01f)
        assertFalse(Tilt.of(Vec3(0f, 1f, 0.5f)).isFlat)
    }

    @Test fun sidewaysIsLevelToo() {
        assertEquals(1, turned(93f).quarter)
        assertEquals(3f, turned(93f).roll, 0.01f)
        assertEquals(3, turned(-93f).quarter)
        assertEquals(-3f, turned(-93f).roll, 0.01f)
        assertEquals(2, turned(178f).quarter)
        assertEquals(2, turned(-178f).quarter)
        assertEquals(2f, turned(-178f).roll, 0.01f)
    }

    @Test fun aTurnedScreenSeesUpAtItsTop() {
        val up = Vec3(0f, 1f, 0f)
        // Turned a quarter counterclockwise, the phone's right side is up.
        assertEquals(up, Vec3(1f, 0f, 0f).onScreen(1).let { it.copy(x = it.x + 0f) })
        assertEquals(up.y, Vec3(0f, -1f, 0f).onScreen(2).y)
        assertEquals(up.y, Vec3(-1f, 0f, 0f).onScreen(3).y)
    }

    @Test fun tremblingIsNotATurn() {
        fun feel(speed: (Float) -> Float) = Shake().apply {
            for (i in 1..200) update(Vec3(0f, speed(i * 0.02f), 0f), i * 20_000_000L)
        }
        val pan = feel { 1f }
        assertEquals(1f, pan.turn, 0.05f)
        assertTrue(pan.jitter < 0.1f)
        val tremble = feel { 0.5f * sin(it * 50) }
        assertTrue("${tremble.turn}", tremble.turn < 0.1f)
        assertEquals(0.35f, tremble.jitter, 0.06f)
    }

    @Test fun eachSituationHasItsOwnAdvice() {
        fun advice(holding: Holding, tilt: Tilt = tilt(), turn: Float = 0f, jitter: Float = 0f, shown: Advice? = null) =
            adviceFor(holding, tilt, turn, jitter, shown)
        assertNull(advice(Holding.PHOTO, tilt(10f, 20f), 2f, 2f))
        assertEquals(Advice.STEADY, advice(Holding.NIGHT, jitter = 0.1f))
        assertNull(advice(Holding.NIGHT, jitter = 0.03f))
        assertEquals(Advice.UPRIGHT, advice(Holding.PORTRAIT, tilt(lean = 20f)))
        assertEquals(Advice.UPRIGHT, advice(Holding.PORTRAIT, tilt(lean = -20f)))
        assertNull("Meant that way", advice(Holding.PORTRAIT, tilt(lean = 60f)))
        assertEquals(Advice.TURN_LEFT, advice(Holding.VIDEO, tilt(roll = 6f)))
        assertEquals(Advice.TURN_RIGHT, advice(Holding.VIDEO, tilt(roll = -6f)))
        assertNull("Meant that way", advice(Holding.VIDEO, tilt(roll = 30f)))
        assertEquals(Advice.SLOWER, advice(Holding.VIDEO, turn = 1f))
        assertEquals(Advice.STEADY, advice(Holding.VIDEO, tilt(6f), 1f, 0.5f))
        // What is shown stays until it is clearly better.
        assertNull(advice(Holding.VIDEO, tilt(roll = 3f)))
        assertEquals(Advice.TURN_LEFT, advice(Holding.VIDEO, tilt(roll = 3f), shown = Advice.TURN_LEFT))
    }

    @Test fun adviceWaitsThenSaysWhenItIsRight() {
        val patience = Patience()
        assertNull(patience.update(Advice.STEADY, 0))
        assertNull(patience.update(null, 300))
        assertNull(patience.update(Advice.STEADY, 400))
        assertNull(patience.update(Advice.STEADY, 1_000))
        assertEquals(Patience.Shown(Advice.STEADY, false), patience.update(Advice.STEADY, 1_200))
        assertEquals(Patience.Shown(Advice.STEADY, false), patience.update(null, 1_300))
        assertEquals(Patience.Shown(Advice.STEADY, true), patience.update(null, 1_700))
        assertNull(patience.update(null, 2_700))
    }

    @Test fun ignoredAdviceIsNotRepeated() {
        val patience = Patience()
        patience.update(Advice.STEADY, 0)
        patience.update(Advice.STEADY, 1_000)
        assertNull(patience.update(Advice.STEADY, 7_500))
        assertNull(patience.update(Advice.STEADY, 20_000))
        patience.update(Advice.SLOWER, 21_000)
        assertEquals(Advice.SLOWER, patience.update(Advice.SLOWER, 22_000)?.advice)
        patience.reset()
        patience.update(Advice.STEADY, 30_000)
        assertEquals(Advice.STEADY, patience.update(Advice.STEADY, 31_000)?.advice)
    }

    @Test fun levelDoesNotFlicker() {
        assertTrue(isLevel(0.5f, was = false))
        assertFalse(isLevel(0.9f, was = false))
        assertTrue(isLevel(-0.9f, was = true))
        assertFalse(isLevel(-1.3f, was = true))
    }
}
