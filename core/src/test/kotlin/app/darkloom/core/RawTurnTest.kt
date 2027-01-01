package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Test

class RawTurnTest {
    private val stored = 1856 to 1392

    @Test fun turnsWhatAndroidLeftOnItsSide() {
        assertEquals(90, missingTurn(90, stored, opened = 1840 to 1376))
        assertEquals(270, missingTurn(270, stored, opened = 613 to 458))
        assertEquals(180, missingTurn(180, stored, opened = 613 to 458))
    }

    @Test fun leavesUprightPicturesAlone() {
        assertEquals(0, missingTurn(0, stored, opened = 613 to 458))
        assertEquals(0, missingTurn(90, stored, opened = 458 to 613))
    }
}
