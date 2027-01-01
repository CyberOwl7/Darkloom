package app.darkloom.engine

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.darkloom.core.BurstFrame
import app.darkloom.core.BurstMerge
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.util.Random

@RunWith(AndroidJUnit4::class)
class BurstMergeTest {
    /** `core` tests what the merging does. This shows that a phone has the memory for it, and logs the time it takes. */
    @Test fun sixFullSizePicturesFitInMemory() {
        val luma = ByteBuffer.allocateDirect(WIDTH * HEIGHT)
        val colour = ByteBuffer.allocateDirect(WIDTH * HEIGHT / 2)
        for (i in 0 until colour.capacity()) colour.put(i, 128.toByte())
        val noise = ByteArray(1 shl 16).also { Random(1).nextBytes(it) }
        val merge = BurstMerge(WIDTH, HEIGHT)
        val start = SystemClock.elapsedRealtime()
        repeat(6) { shot ->
            val row = ByteArray(WIDTH)
            for (y in 0 until HEIGHT) {
                for (x in 0 until WIDTH) {
                    val square = if (((x + shot * 9) / 150 + (y + shot * 5) / 110) % 3 == 0) 40 else 0
                    row[x] = (50 + square + noise[(y * 7919 + x + shot * 4099) and 0xFFFF] / 12).toByte()
                }
                luma.position(y * WIDTH)
                luma.put(row)
            }
            val before = SystemClock.elapsedRealtime()
            val frame = BurstFrame(luma, WIDTH, colour, colour.duplicate(), WIDTH, 2, exposure = 100f)
            assertTrue("Picture $shot", merge.add(frame))
            Log.i(TAG, "Picture $shot took ${SystemClock.elapsedRealtime() - before} ms, ${used()} MB in use")
        }
        val before = SystemClock.elapsedRealtime()
        var rows = 0
        assertTrue(merge.finish { _, count, _ -> rows += count })
        assertTrue(rows == HEIGHT)
        val end = SystemClock.elapsedRealtime()
        Log.i(TAG, "Finishing took ${end - before} ms, ${used()} MB in use, ${end - start} ms with making the pictures")
    }

    private fun used() = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1_000_000 }

    private companion object {
        const val TAG = "BurstMergeTest"
        const val WIDTH = 4080
        const val HEIGHT = 3072
    }
}
