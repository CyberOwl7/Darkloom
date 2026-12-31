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

    /** The phone draws straight lines between the points, so check halfway along each one. */
    @Test fun staysCloseToSrgbBetweenItsPoints() {
        for ((a, b) in points.zipWithNext()) {
            val exact = LookMath.toEncoded((a.first + b.first) / 2)
            assertEquals(exact, (a.second + b.second) / 2, 1.5f / 255)
        }
    }
}
