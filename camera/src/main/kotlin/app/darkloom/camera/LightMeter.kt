package app.darkloom.camera

import android.annotation.SuppressLint
import android.graphics.Color
import android.hardware.DataSpace
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import app.darkloom.core.PlainLight
import app.darkloom.core.Scene
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Works out how much a Natural picture has to be brightened, from small frames that show what the preview
 * shows, brightening included. Use it on [executor]'s thread only.
 */
internal class LightMeter(
    private val executor: Executor,
    private val asked: () -> Float,
    private val canChange: () -> Boolean,
    private val onChange: () -> Unit,
) {
    /** In stops. It is kept while the camera is closed, so the next picture starts about right. */
    var brightening = 0f
        private set
    private var next = 0L
    private var isFirst = true
    private var first: CompletableDeferred<Unit>? = null

    fun useCase(): ImageAnalysis {
        isFirst = true
        first = CompletableDeferred()
        waitFor(FIRST_MS)
        return ImageAnalysis.Builder().build().apply {
            setAnalyzer(executor) { frame -> frame.use { if (SystemClock.uptimeMillis() >= next && canChange()) measure(it) } }
        }
    }

    /** Waits until the scene has been measured once, so the first photo is not too dark. It gives up after a moment. */
    suspend fun awaitFirst() {
        withTimeoutOrNull(LONGEST_WAIT_MS) { first?.await() }
    }

    /** Call this when the camera closes or refuses the use case. */
    fun stop() {
        first = null
    }

    /** Call this when the exposure is about to change, which takes the camera a moment. */
    fun exposureChanges() = waitFor(EXPOSURE_MS)

    private fun measure(frame: ImageProxy) {
        waitFor(REPEAT_MS)
        val wanted = PlainLight.next(Scene.of(frame.greys()), brightening, asked())
        // Little by little after the first time, so the live picture never jumps.
        val share = if (isFirst) 1f else 0.4f
        isFirst = false
        if (abs(wanted - brightening) >= SMALLEST_STEP) {
            brightening += (wanted - brightening) * share
            onChange()
        }
        first?.complete(Unit)
    }

    private fun waitFor(ms: Long) {
        next = maxOf(next, SystemClock.uptimeMillis() + ms)
    }

    private companion object {
        const val FIRST_MS = 300L
        /** Long enough for a change to reach the frames, or the same darkness would be corrected twice. */
        const val REPEAT_MS = 300L
        const val LONGEST_WAIT_MS = 1_500L
        const val EXPOSURE_MS = 1_000L
        const val SMALLEST_STEP = 0.08f
    }
}

/** A small copy of the frame in black and white, which is all that brightness needs. */
// Lint does not know that an image's data space is one of the DataSpace numbers.
@SuppressLint("WrongConstant")
@OptIn(ExperimentalGetImage::class)
private fun ImageProxy.greys(): IntArray {
    val plane = planes[0]
    val isLimited = image?.let { DataSpace.getRange(it.dataSpace) == DataSpace.RANGE_LIMITED } == true
    return IntArray(WIDTH * HEIGHT) { i ->
        val x = (i % WIDTH) * width / WIDTH
        val y = (i / WIDTH) * height / HEIGHT
        val stored = plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xFF
        val tone = if (isLimited) ((stored - 16) * 255 / 219).coerceIn(0, 255) else stored
        Color.rgb(tone, tone, tone)
    }
}

private const val WIDTH = 64
private const val HEIGHT = 48
