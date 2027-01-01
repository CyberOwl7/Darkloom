package app.darkloom.camera

import app.darkloom.core.LookMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardCurveTest {
    private val points = standardCurve().toList().chunked(2).map { (x, y) -> x to y }

    @Test fun coversTheWholeRangeInOrder() {
        assertEquals(0f to 0f, points.first())
        assertEquals(1f to 1f, points.last())
        assertTrue(points.zipWithNext().all { (a, b) -> a.first < b.first && a.second < b.second })
        // Android refuses points outside this range.
        assertTrue(points.all { it.first in 0f..1f && it.second in 0f..1f })
    }

    @Test fun aBrightenedCurveReachesWhiteEarlyAndStaysThere() {
        for (stops in listOf(0.01f, 1f, 2f)) {
            val brightened = standardCurve(stops).toList().chunked(2).map { (x, y) -> x to y }
            assertEquals(0f to 0f, brightened.first())
            assertEquals(1f to 1f, brightened.last())
            assertTrue(brightened.zipWithNext().all { (a, b) -> a.first < b.first && a.second <= b.second })
            assertTrue(brightened.all { it.first in 0f..1f && it.second in 0f..1f })
        }
        // One stop makes half the light look like all of it.
        val grey = standardCurve(1f).toList().chunked(2).first { (_, y) -> y > 0.45f }
        assertEquals(grey[1], LookMath.toEncoded(grey[0] * 2), 0.001f)
    }

    /** The phone draws straight lines between the points, so check halfway along each one. */
    @Test fun staysCloseToSrgbBetweenItsPoints() {
        for ((a, b) in points.zipWithNext()) {
            val exact = LookMath.toEncoded((a.first + b.first) / 2)
            assertEquals(exact, (a.second + b.second) / 2, 1.5f / 255)
        }
    }
}
