package app.darkloom.gallery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size

/** How far a picture is zoomed in and moved. [offset] is from the centre, in screen pixels. */
internal class Zoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    val isZoomed get() = scale > 1.01f

    /** Keeps whatever is under [centre] under the fingers, and never shows past the edge. */
    fun change(centre: Offset, pan: Offset, by: Float, screen: Size) {
        val next = (scale * by).coerceIn(1f, LARGEST)
        val fromMiddle = centre - Offset(screen.width / 2, screen.height / 2)
        val moved = (offset - fromMiddle) * (next / scale) + fromMiddle + pan
        val limitX = screen.width * (next - 1) / 2
        val limitY = screen.height * (next - 1) / 2
        scale = next
        offset = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
    }

    fun toggle(at: Offset, screen: Size) = if (isZoomed) reset() else change(at, Offset.Zero, 3f, screen)

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    private companion object {
        const val LARGEST = 10f
    }
}
