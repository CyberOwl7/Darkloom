package app.darkloom.gallery

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ZoomTest {
    private val screen = Size(1000f, 2000f)

    @Test fun thePointUnderTheFingersStaysPut() {
        val zoom = Zoom()
        val fingers = Offset(300f, 700f)
        zoom.change(fingers, Offset.Zero, 2f, screen)
        val middle = Offset(500f, 1000f)
        val before = fingers - middle
        val after = before * zoom.scale + zoom.offset
        assertEquals(before.x, after.x, 0.01f)
        assertEquals(before.y, after.y, 0.01f)
    }

    @Test fun thePictureCannotBeDraggedOffScreen() {
        val zoom = Zoom()
        zoom.change(Offset(500f, 1000f), Offset(9_000f, -9_000f), 2f, screen)
        assertEquals(Offset(500f, -1000f), zoom.offset)
    }

    @Test fun zoomingOutEndsCentred() {
        val zoom = Zoom()
        zoom.toggle(Offset(100f, 100f), screen)
        zoom.change(Offset(900f, 900f), Offset.Zero, 0.01f, screen)
        assertFalse(zoom.isZoomed)
        assertEquals(Offset.Zero, zoom.offset)
    }
}
