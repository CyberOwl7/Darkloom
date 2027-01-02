package app.darkloom.camera

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import app.darkloom.core.CameraTuning
import app.darkloom.core.NightLight
import app.darkloom.core.PlainLight
import app.darkloom.core.Scene
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Works out how much a Natural picture has to be brightened, from small frames that show what the preview
 * shows, brightening included. The frames are small and measured in the background, so the preview stays smooth.
 * Use it on [executor]'s thread only, which is also where it calls back.
 */
internal class LightMeter(
    private val executor: Executor,
    private val tuning: CameraTuning,
    private val asked: () -> Float,
    private val canChange: () -> Boolean,
    private val onChange: () -> Unit,
) {
    /** In stops. It is kept while the camera is closed, so the next picture starts about right. */
    var brightening = 0f
        private set
    /** How much more light a night photo needs than the camera's own exposure, in stops. Null until measured. */
    var nightStops: Float? = null
        private set
    private val next = AtomicLong()
    private var isFirst = true
    private var first: CompletableDeferred<Unit>? = null

    fun useCase(): ImageAnalysis {
        isFirst = true
        val session = CompletableDeferred<Unit>().also { first = it }
        waitFor(FIRST_MS)
        val small = ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
        ).build()
        return ImageAnalysis.Builder().setResolutionSelector(small).build().apply {
            setAnalyzer(Dispatchers.Default.asExecutor()) { frame ->
                frame.use {
                    if (SystemClock.uptimeMillis() < next.get()) return@use
                    waitFor(REPEAT_MS)
                    val scene = Scene.of(it.greys())
                    // A camera that has closed since then no longer matters.
                    executor.execute { if (first === session && canChange()) follow(scene) }
                }
            }
        }
    }

    /** Waits until the scene has been measured once, so the first photo is not too dark. It gives up after a moment. */
    suspend fun awaitFirst() {
        withTimeoutOrNull(LONGEST_WAIT_MS) { first?.await() }
    }

    /** Call this when the camera closes or refuses the use case. */
    fun stop() {
        first = null
        nightStops = null
    }

    /** Call this when the exposure is about to change, which takes the camera a moment. */
    fun exposureChanges() = waitFor(EXPOSURE_MS)

    private fun follow(scene: Scene) {
        nightStops = NightLight.stops(scene, asked(), tuning) + brightening
        val wanted = PlainLight.next(scene, brightening, asked(), tuning)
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
        next.accumulateAndGet(SystemClock.uptimeMillis() + ms, ::maxOf)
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
