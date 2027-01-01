package app.darkloom.core

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The samples were made with Pillow. `MovingPicturesTest` in `gallery` checks how their frames look together. */
class AnimatedPngTest {
    private fun sample(name: String) = File(javaClass.getResource("/$name")!!.toURI())

    private fun <T> open(file: File, use: (AnimatedPng?) -> T): T =
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { use(AnimatedPng.read(it)) }

    @Test fun everyFrameIsAPictureOfItsOwn() {
        for (name in listOf("apng-00.png", "apng-10.png", "apng-21.png")) {
            open(sample(name)) { png ->
                assertEquals(40, png!!.width)
                assertEquals(30, png.height)
                // In "apng-10" the first of the six pictures is not part of the animation.
                assertEquals(name, if (name == "apng-10.png") 5 else 6, png.frames.size)
                for (frame in png.frames) {
                    val picture = ImageIO.read(png.png(frame).inputStream())
                    assertEquals(frame.width, picture.width)
                    assertEquals(frame.height, picture.height)
                }
            }
        }
        open(sample("apng-00.png")) { assertEquals(listOf(100, 50, 70, 100, 100, 300), it!!.frames.map { frame -> frame.delayMs }) }
    }

    @Test fun anUnfinishedDownloadShowsWhatArrived() {
        val bytes = sample("apng-00.png").readBytes()
        val part = File.createTempFile("part", ".png")
        try {
            part.writeBytes(bytes.copyOf(bytes.size * 2 / 3))
            open(part) { assertNotNull(it) }
            // Cut anywhere or damaged, it must never throw.
            for (size in bytes.indices step 7) {
                part.writeBytes(bytes.copyOf(size))
                open(part) { it?.frames?.forEach(it::png) }
                part.writeBytes(bytes.clone().also { all -> for (i in size until minOf(size + 4, all.size)) all[i] = -1 })
                open(part) { it?.frames?.forEach(it::png) }
            }
        } finally {
            part.delete()
        }
    }

    @Test fun aStillPictureIsNotAnimated() {
        val still = File.createTempFile("still", ".png")
        try {
            ImageIO.write(java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", still)
            open(still) { assertNull(it) }
        } finally {
            still.delete()
        }
    }
}
