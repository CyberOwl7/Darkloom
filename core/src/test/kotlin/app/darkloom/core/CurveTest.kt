package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CurveTest {
    @Test fun straightCurveChangesNothing() {
        for (i in 0..100) assertEquals(i / 100f, Curve().at(i / 100f), 1e-6f)
    }

    @Test fun passesThroughItsPointsWithoutOvershooting() {
        val curve = Curve.of(0f to 0f, 0.4f to 0.8f, 0.5f to 0.82f, 1f to 1f)
        for (p in curve.points) assertEquals(p.y, curve.at(p.x), 1e-5f)
        val heights = (0..1000).map { curve.at(it / 1000f) }
        assertTrue(heights.zipWithNext().all { (a, b) -> b >= a - 1e-5f })
        assertTrue(heights.all { it in 0f..1.00001f })
    }

    @Test fun tableIsCloseToTheCurve() {
        val curves = Curves(all = Look.TEST.curves.all)
        val table = curves.table()
        for (i in 0..1000) {
            val at = i / 1000f * (Curves.STEPS - 1)
            val low = minOf(at.toInt(), Curves.STEPS - 2)
            val drawn = table[low * 3] + (table[low * 3 + 3] - table[low * 3]) * (at - low)
            assertEquals(curves.all.at(i / 1000f), drawn, 1 / 255f)
        }
    }

    @Test fun pointsStayInOrder() {
        val (curve, index) = checkNotNull(Curve().add(0.5f, 0.7f))
        assertEquals(1, index)
        assertEquals(1f - Curve.MIN_GAP, curve.move(1, 2f, 2f).points[1].x)
        assertEquals(0f, curve.move(0, 0.4f, 0.2f).points[0].x)
        assertNull(curve.add(0.51f, 0.5f))
        assertEquals(curve, curve.remove(0))
        assertEquals(Curve(), curve.remove(1))
    }
}
