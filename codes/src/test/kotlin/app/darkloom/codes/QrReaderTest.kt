package app.darkloom.codes

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrReaderTest {
    private val link = "https://example.com/menu?table=12"
    private val reader = QrReader()

    private fun read(picture: ByteArray) = reader.read(picture, WIDTH, HEIGHT)

    /** A grey desk with a code on it, [part] of the picture's height across. */
    private fun photo(
        part: Double = 0.4, degrees: Double = 0.0, isMirrored: Boolean = false, isInverted: Boolean = false, noise: Int = 0, slant: Double = 0.0,
    ): ByteArray {
        val code = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 0, 0)
        val random = Random(1)
        val turn = Math.toRadians(degrees)
        return ByteArray(WIDTH * HEIGHT) { i ->
            val x = (i % WIDTH - WIDTH / 2.0) / HEIGHT
            val y = (i / WIDTH - HEIGHT / 2.0) / HEIGHT
            // Further away towards the top, as on a table.
            val far = 1 - slant * y
            val u = (x * cos(turn) + y * sin(turn)) * far * (if (isMirrored) -1 else 1)
            val v = (y * cos(turn) - x * sin(turn)) * far
            val column = ((u / part + 0.5) * code.width).let { if (it < 0) -1 else it.toInt() }
            val row = ((v / part + 0.5) * code.height).let { if (it < 0) -1 else it.toInt() }
            val isCode = column in 0 until code.width && row in 0 until code.height
            val tone = when {
                !isCode -> 120
                code[column, row] != isInverted -> 45
                else -> 200
            }
            (tone + if (noise > 0) random.nextInt(-noise, noise + 1) else 0).coerceIn(0, 255).toByte()
        }
    }

    @Test fun readsCodesHoweverTheyLie() {
        assertEquals(link, read(photo()))
        for (degrees in listOf(20.0, 45.0, 90.0, 180.0, 260.0)) assertEquals("$degrees", link, read(photo(degrees = degrees)))
        assertEquals("mirrored", link, read(photo(isMirrored = true)))
        assertEquals("inverted", link, read(photo(isInverted = true)))
        assertEquals("noisy", link, read(photo(noise = 40)))
        assertEquals("slanted", link, read(photo(slant = 0.5)))
        assertEquals("small", link, read(photo(part = 0.14)))
        assertEquals("large", link, read(photo(part = 0.9)))
    }

    @Test fun findsNothingWhereThereIsNothing() {
        assertNull(read(ByteArray(WIDTH * HEIGHT)))
        assertNull(read(Random(2).nextBytes(WIDTH * HEIGHT)))
        // A reader that failed once must still read the next picture.
        assertEquals(link, read(photo()))
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 960
    }
}
