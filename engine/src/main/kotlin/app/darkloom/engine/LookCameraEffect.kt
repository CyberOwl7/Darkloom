package app.darkloom.engine

import android.util.Log
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import app.darkloom.core.LensMatch
import app.darkloom.core.LensStep
import app.darkloom.core.Look
import java.util.concurrent.Executor
import kotlin.concurrent.thread

/**
 * Applies the look to the live camera preview. [look] is read on every frame. Call [close] once the
 * camera has been unbound for good. CameraX refuses it beside Ultra HDR or RAW photos; use
 * [LookPreview] there.
 */
class LookCameraEffect private constructor(
    private val processor: Processor,
    onError: (Throwable) -> Unit,
) : CameraEffect(PREVIEW, processor.executor, processor, onError), AutoCloseable {

    constructor(
        look: () -> Look,
        onFrameStats: (FrameStats) -> Unit = {},
        onError: (Throwable) -> Unit = { Log.e("LookCameraEffect", "Camera look failed", it) },
    ) : this(Processor(look, onFrameStats), onError)

    override fun close() = processor.close()
}

/**
 * Hides changes of lens in the live picture and the recording alike. Call [close] once the camera has been
 * unbound for good.
 */
class LensMatchEffect private constructor(
    private val processor: Processor,
    onError: (Throwable) -> Unit,
) : CameraEffect(PREVIEW or VIDEO_CAPTURE, processor.executor, processor, onError), AutoCloseable {

    constructor(
        match: LensMatch,
        onError: (Throwable) -> Unit = { Log.e("LensMatchEffect", "Lens matching failed", it) },
    ) : this(Processor({ Look.NEUTRAL }, match = match), onError)

    init {
        thread(name = "LensMatch warm-up", priority = Thread.MIN_PRIORITY) { LensStep.warmUp() }
    }

    override fun close() = processor.close()
}

private class Processor(
    look: () -> Look,
    onFrameStats: (FrameStats) -> Unit = {},
    match: LensMatch? = null,
) : SurfaceProcessor {
    private val frames = LiveFrames(look, onFrameStats, onSample = null, match)
    val executor = Executor { frames.execute(it) }

    // Used only on the thread of [frames].
    private val outputs = mutableSetOf<SurfaceOutput>()

    override fun onInputSurface(request: SurfaceRequest) = frames.addInput(request)

    override fun onOutputSurface(output: SurfaceOutput) {
        if (frames.closed) {
            output.close()
            return
        }
        outputs += output
        val surface = output.getSurface(executor) {
            frames.renderer.removeOutput(output)
            outputs -= output
            output.close()
        }
        frames.renderer.addOutput(
            output, surface, output.size.width, output.size.height, output::updateTransformMatrix,
        )
    }

    fun close() = frames.close {
        outputs.forEach {
            frames.renderer.removeOutput(it)
            it.close()
        }
        outputs.clear()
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
