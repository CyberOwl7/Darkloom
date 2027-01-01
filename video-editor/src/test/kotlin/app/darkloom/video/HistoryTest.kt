package app.darkloom.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HistoryTest {
    @Test fun undoAndRedo() {
        val history = History(1).change(2).change(3)
        assertEquals(2, history.undo().now)
        assertEquals(3, history.undo().undo().redo().redo().now)
        assertFalse(history.undo().change(9).canRedo)
    }

    @Test fun oneDragIsOneStep() {
        val dragged = History(0).change(1, "a").change(2, "a").change(3, "a")
        assertEquals(0, dragged.undo().now)
        assertEquals(3, dragged.endGesture().change(4, "a").undo().now)
        assertEquals(3, dragged.change(4, "b").undo().now)
    }

    @Test fun changingNothingAddsNoStep() = assertFalse(History(1).change(1).canUndo)
}
