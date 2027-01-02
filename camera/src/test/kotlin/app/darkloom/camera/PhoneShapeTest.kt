package app.darkloom.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PhoneShapeTest {
    private fun parts(pose: Pose) = PhoneShape.faces(pose).map { it.part }.toSet()

    @Test fun theScreenIsSeenFromTheFrontOnly() {
        assertTrue(PhoneShape.Part.SCREEN in parts(Pose.of(0f, 0f)))
        assertTrue(PhoneShape.Part.SCREEN in parts(Pose.of(40f, 90f)))
        val behind = parts(Pose.of(0f, 0f).turned(Vec3(0f, Math.PI.toFloat(), 0f)))
        assertTrue(PhoneShape.Part.SCREEN !in behind && PhoneShape.Part.FRONT in behind)
    }

    @Test fun turningClockwiseMovesTheTopToTheRight() {
        assertEquals(1f, Pose.of(0f, 90f).top.x, 1e-5f)
        // Leaning back, the screen looks up and the top goes away from the user.
        val back = Pose.of(30f, 0f)
        assertEquals(0.5f, back.front.y, 1e-5f)
        assertEquals(-0.5f, back.top.z, 1e-5f)
    }

    @Test fun poseAndTiltAgree() {
        // Where up is, as the phone in this pose would feel it.
        fun felt(pose: Pose) = Tilt.of(Vec3(pose.right.y, pose.top.y, pose.front.y))
        val tilt = felt(Pose.of(lean = 20f, clockwise = 96f))
        assertEquals(1, tilt.quarter)
        assertEquals(6f, tilt.roll, 0.01f)
        assertEquals(20f, tilt.lean, 0.01f)
    }

    @Test fun theShapeStaysInItsBox() {
        for (lean in -40..40 step 20) for (turn in 0..270 step 45) {
            val points = PhoneShape.faces(Pose.of(lean.toFloat(), turn.toFloat())).flatMap { it.points.toList() }
            assertTrue(points.all { abs(it) < 1.05f })
        }
    }
}
