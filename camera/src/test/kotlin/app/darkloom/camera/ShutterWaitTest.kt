package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShutterWaitTest {
    private val times = NightTimes(holdMs = 2_000, workMs = 2_000)

    @Test fun theRingNeverGoesBackOrFillsEarly() {
        val wait = ShutterWait(times, 1_000)
        var last = 0f
        for (now in 1_000L..30_000L step 50) {
            if (now == 6_000L) wait.mayMove(now)
            val part = wait.part(now)
            assertTrue("$now", part >= last && part < 1f)
            last = part
        }
        assertTrue(last > 0.99f)
    }

    @Test fun holdingEndsAtItsMark() {
        val wait = ShutterWait(times, 0)
        assertEquals(0.25f, wait.part(1_000), 0.01f)
        assertTrue(wait.part(60_000) <= times.holdShare)
        wait.mayMove(60_000)
        assertEquals(0.75f, wait.part(61_000), 0.01f)
    }

    @Test fun aPhoneTeachesItsOwnTimes() {
        var learnt = times
        repeat(8) {
            val wait = ShutterWait(learnt, 0)
            wait.mayMove(1_000)
            learnt = wait.learn(5_000)
        }
        assertEquals(1_000f, learnt.holdMs.toFloat(), 30f)
        assertEquals(4_000f, learnt.workMs.toFloat(), 30f)
    }

    @Test fun aPhoneThatNeverSaysWhenToMoveIsAllHolding() {
        var learnt = times
        repeat(14) { learnt = ShutterWait(learnt, 0).learn(3_000) }
        assertEquals(1f, learnt.holdShare, 0.01f)
    }
}
