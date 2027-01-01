package app.darkloom.eraser

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.hypot

/** Runs the real model. */
@RunWith(AndroidJUnit4::class)
class EraserModelTest {
    private val side = EraserModel.SIDE

    @Test fun aSpotOnAPlainWallDisappears() {
        val wall = 0xFF8090A0.toInt()
        val spot = { i: Int -> hypot(i % side - 256f, i / side - 256f) }
        val picture = IntArray(side * side) { if (spot(it) < 40) 0xFFC02010.toInt() else wall }
        val hole = BooleanArray(side * side) { spot(it) < 50 }
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val filled = EraserModel.fill(assets, picture, hole)
        for (i in filled.indices) {
            if (!hole[i]) assertEquals(wall, filled[i])
            else for (shift in listOf(0, 8, 16)) {
                assertEquals("at ${i % side}, ${i / side}", (wall shr shift and 255).toFloat(), (filled[i] shr shift and 255).toFloat(), 16f)
            }
        }
    }
}
