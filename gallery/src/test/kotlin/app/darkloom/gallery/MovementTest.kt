package app.darkloom.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class MovementTest {
    @Test fun theFirstBytesTellWhetherAFileCanMove() {
        val expected = mapOf(
            "moving.gif" to Movement.ANDROID,
            "moving.webp" to Movement.ANDROID,
            "moving.avif" to Movement.ANDROID,
            "moving.heif" to Movement.ANDROID,
            "moving.png" to Movement.PNG,
            "still.webp" to Movement.NONE,
            "still.avif" to Movement.NONE,
            "moving.mp4" to Movement.NONE,
        )
        for ((name, kind) in expected) {
            val head = File("src/androidTest/assets/$name").readBytes().copyOf(64)
            assertEquals(name, kind, movement(head))
        }
        assertEquals(Movement.NONE, movement(ByteArray(3)))
        assertEquals(Movement.NONE, movement(ByteArray(64)))
    }
}
