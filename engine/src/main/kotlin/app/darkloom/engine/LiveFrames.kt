package app.darkloom.engine

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.camera.core.SurfaceRequest
import app.darkloom.core.LensMatch
import app.darkloom.core.Look

/**
 * Takes frames from the camera and draws them through the look on its own thread. [onSample] gets a
 * small copy of a frame before the look, a few times a second.
 */
internal class LiveFrames(
    look: () -> Look,
    private val onFrameStats: (FrameStats) -> Unit,
    private val onSample: ((IntArray) -> Unit)?,
    match: LensMatch? = null,
) {
    private val thread = HandlerThread("LookCamera").apply { start() }
    private val handler = Handler(thread.looper)

    // Everything below is used only on [thread].
    val renderer by lazy { LiveRenderer(match, look) }
    var closed = false
        private set
    private var openInputs = 0
    private val meter = FrameMeter()
    private var frame = 0

    /** Returns false if the thread has already ended. */
    fun execute(task: Runnable): Boolean = handler.post(task)

    fun addInput(request: SurfaceRequest) {
        if (closed) {
            request.willNotProvideSurface()
            return
        }
        val input = renderer.Input(request.resolution.width, request.resolution.height)
        openInputs++
        input.texture.setOnFrameAvailableListener({
            if (!closed) {
                val start = SystemClock.elapsedRealtimeNanos()
                if (!input.drawFrame()) return@setOnFrameAvailableListener
                if (onSample != null && frame++ % FRAMES_PER_SAMPLE == 0) input.sample()?.let(onSample)
                meter.add(start, SystemClock.elapsedRealtimeNanos())?.let(onFrameStats)
            }
        }, handler)
        request.provideSurface(input.surface, ::execute) {
            input.release()
            openInputs--
            finishIfIdle()
        }
    }

    /** [removeOutputs] runs first, on [thread]. */
    fun close(removeOutputs: () -> Unit) {
        execute {
            if (!closed) {
                closed = true
                removeOutputs()
                finishIfIdle()
            }
        }
    }

    /** The camera may still hold an input surface after [close], so wait for its release. */
    private fun finishIfIdle() {
        if (closed && openInputs == 0) {
            renderer.close()
            thread.quitSafely()
        }
    }

    private companion object {
        const val FRAMES_PER_SAMPLE = 6
    }
}
