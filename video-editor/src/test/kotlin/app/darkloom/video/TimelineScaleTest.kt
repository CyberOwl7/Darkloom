package app.darkloom.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineScaleTest {
    private val edit = VideoEdit(
        clips = listOf(Clip("a", 2_000, id = 1), Clip("b", 2_000, id = 2)), width = 16, height = 9,
        captions = listOf(Caption("x", 0, 1_000, id = 3), Caption("y", 500, 1_500, id = 4)),
    )

    /** One pixel is 10 ms, and the playhead at 1 s is at pixel 500. */
    private val scale = TimelineScale(1_000, 500f, 0.1f)

    @Test fun timesAndPixelsAgree() {
        assertEquals(600f, scale.x(2_000))
        assertEquals(2_000L, scale.time(600f))
    }

    @Test fun onlyTheSelectedClipHasEnds() {
        assertEquals(Grip.Body(1), edit.gripAt(null, 598f, scale, null, 20f))
        assertEquals(Grip.End(1), edit.gripAt(null, 598f, scale, 1, 20f))
        assertEquals(Grip.Start(2), edit.gripAt(null, 598f, scale, 2, 20f))
        assertEquals(Grip.Start(1), edit.gripAt(null, 390f, scale, 1, 20f))
    }

    @Test fun emptySpaceHoldsNothing() = assertNull(edit.gripAt(null, 390f, scale, 2, 20f))

    @Test fun captionsAreFoundInTheirOwnRow() {
        assertEquals(Grip.Body(3), edit.gripAt(0, 475f, scale, null, 5f))
        assertEquals(Grip.Body(4), edit.gripAt(1, 475f, scale, null, 5f))
        assertNull(edit.gripAt(2, 475f, scale, 4, 5f))
    }
}
