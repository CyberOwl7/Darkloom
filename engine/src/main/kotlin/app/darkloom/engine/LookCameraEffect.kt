package app.darkloom.engine

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import app.darkloom.core.Look
import java.util.concurrent.Executor

/**
 * Applies the look to the live camera preview. [look] is read on every frame. Call [close] once the
 * camera has been unbound for good. [onSample] gets a small copy of a frame before the look, a few
 * times a second, on the effect's own thread.
 */
class LookCameraEffect private constructor(
    private val processor: Processor,
    onError: (Throwable) -> Unit,
) : CameraEffect(PREVIEW, processor.executor, processor, onError), AutoCloseable {

    constructor(
        look: () -> Look,
        onFrameStats: (FrameStats) -> Unit = {},
        onSample: ((IntArray) -> Unit)? = null,
        onError: (Throwable) -> Unit = { Log.e("LookCameraEffect", "Camera look failed", it) },
    ) : this(Processor(look, onFrameStats, onSample), onError)

    override fun close() = processor.close()

    private class Processor(
        look: () -> Look,
        private val onFrameStats: (FrameStats) -> Unit,
        private val onSample: ((IntArray) -> Unit)?,
    ) : SurfaceProcessor {
        private val thread = HandlerThread("LookCamera").apply { start() }
        private val handler = Handler(thread.looper)
        val executor = Executor { handler.post(it) }

        // Everything below is used only on [thread].
        private val renderer by lazy { LiveRenderer(look) }
        private val outputs = mutableSetOf<SurfaceOutput>()
        private var openInputs = 0
        private var closed = false
        private val meter = FrameMeter()
        private var frame = 0

        override fun onInputSurface(request: SurfaceRequest) {
            if (closed) {
                request.willNotProvideSurface()
                return
            }
            val input = renderer.Input(request.resolution.width, request.resolution.height)
            openInputs++
            input.texture.setOnFrameAvailableListener({
                if (!closed) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    input.drawFrame()
                    if (onSample != null && frame++ % FRAMES_PER_SAMPLE == 0) onSample(input.sample())
                    meter.add(start, SystemClock.elapsedRealtimeNanos())?.let(onFrameStats)
                }
            }, handler)
            request.provideSurface(input.surface, executor) {
                input.release()
                openInputs--
                finishIfIdle()
            }
        }

        override fun onOutputSurface(output: SurfaceOutput) {
            if (closed) {
                output.close()
                return
            }
            outputs += output
            val surface = output.getSurface(executor) {
                renderer.removeOutput(output)
                outputs -= output
                output.close()
            }
            renderer.addOutput(
                output, surface, output.size.width, output.size.height, output::updateTransformMatrix,
            )
        }

        fun close() = executor.execute {
            if (!closed) {
                closed = true
                outputs.forEach {
                    renderer.removeOutput(it)
                    it.close()
                }
                outputs.clear()
                finishIfIdle()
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
}

/** One second of live preview. [renderMs] is the time spent on our side, not GPU time. */
data class FrameStats(val fps: Float, val renderMs: Float, val longestGapMs: Float)

internal class FrameMeter {
    private var windowStart = 0L
    private var previous = 0L
    private var frames = 0
    private var busy = 0L
    private var longest = 0L

    fun add(startNs: Long, endNs: Long): FrameStats? {
        if (previous == 0L) {
            windowStart = startNs
            previous = startNs
            return null
        }
        frames++
        busy += endNs - startNs
        longest = maxOf(longest, startNs - previous)
        previous = startNs
        val elapsed = startNs - windowStart
        if (elapsed < 1_000_000_000L) return null
        val stats = FrameStats(frames * 1e9f / elapsed, busy / 1e6f / frames, longest / 1e6f)
        windowStart = startNs
        frames = 0
        busy = 0
        longest = 0
        return stats
    }
}
