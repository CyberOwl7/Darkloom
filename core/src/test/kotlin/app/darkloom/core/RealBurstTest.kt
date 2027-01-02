package app.darkloom.core

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO

/**
 * Merges real pictures, to judge the result by eye. Set DARKLOOM_BURST to a folder with `0-0.raw` (picture, plane) and
 * so on, as `BurstSpeedTest` keeps them, and DARKLOOM_BURST_OUT to one for the results. Otherwise it is skipped.
 * DARKLOOM_BURST_SIZE is width, height and the row stride of all planes, such as 4080x3072x4096.
 */
class RealBurstTest {
    @Test fun merge() {
        val folder = System.getenv("DARKLOOM_BURST")?.let(::File)
        assumeTrue("No pictures", folder != null)
        val out = File(checkNotNull(System.getenv("DARKLOOM_BURST_OUT"))).also { it.mkdirs() }
        val (width, height, stride) = checkNotNull(System.getenv("DARKLOOM_BURST_SIZE")).split("x").map { it.toInt() }
        val merge = BurstMerge(width, height)
        val start = System.nanoTime()
        var shot = 0
        while (File(folder, "$shot-0.raw").exists()) {
            val (y, u, v) = (0..2).map { ByteBuffer.wrap(File(folder, "$shot-$it.raw").readBytes()) }
            val taken = merge.add(BurstFrame(y, stride, u, v, stride, 2, exposure = 1f))
            println("Picture $shot: $taken")
            if (shot < BurstMerge.CHOICE) write(File(out, "single-$shot.png"), width, height) { x, row -> colour(y, u, v, stride, x, row) }
            shot++
        }
        val pixels = IntArray(width * height)
        assertTrue(merge.finish { y, rows, strip -> strip.copyInto(pixels, y * width, 0, rows * width) })
        println("Merged ${merge.merged} of $shot in ${(System.nanoTime() - start) / 1_000_000} ms, with reading")
        write(File(out, "merged.png"), width, height) { x, y -> pixels[y * width + x] }
    }

    private fun colour(y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, stride: Int, x: Int, row: Int): Int {
        val light = (y.get(row * stride + x).toInt() and 0xFF).toFloat()
        val at = row / 2 * stride + x / 2 * 2
        val cb = (u.get(at).toInt() and 0xFF) - 128
        val cr = (v.get(at).toInt() and 0xFF) - 128
        fun tone(value: Float) = (value + 0.5f).toInt().coerceIn(0, 255)
        return (tone(light + 1.402f * cr) shl 16) or (tone(light - 0.344136f * cb - 0.714136f * cr) shl 8) or tone(light + 1.772f * cb)
    }

    private fun write(file: File, width: Int, height: Int, pixel: (Int, Int) -> Int) {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, pixel(x, y))
        ImageIO.write(image, "png", file)
    }
}
