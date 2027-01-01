package app.darkloom.camera

import android.os.Build
import app.darkloom.core.CameraTuning
import kotlin.math.log2

/** The settings judged on this phone, or the general ones if it was never tuned. */
fun tuningOfThisPhone() = CameraTuning.of(Build.MANUFACTURER, Build.DEVICE)

/** A situation the camera adapts to by itself. */
enum class SceneMode { NIGHT, MACRO }

/**
 * How bright the scene is, worked out from what automatic exposure chose. It is the usual exposure value at
 * ISO 100: a lit living room is about 6, a room with one weak lamp about 3, a street at night about 1.
 */
internal fun sceneLight(exposure: ManualSettings.Exposure, aperture: Float): Float =
    log2(aperture * aperture / (exposure.shutterNs / 1e9f)) - log2(exposure.iso / 100f)

/** Whether it is dark enough for night mode, or null when it is too close to call. */
internal fun looksDark(light: Float, tuning: CameraTuning): Boolean? = when {
    light < tuning.darkBelow -> true
    light > tuning.brightAbove -> false
    else -> null
}

/** The phone's standard lens, [from], and the wider one that can focus closer, [to]. */
internal data class CloseUp(val from: Lens, val to: Lens, private val tuning: CameraTuning = CameraTuning.GENERAL) {
    /** Zooms at which the other lens can take over without the view changing visibly. */
    val zooms = from.zoom * 0.98f..from.zoom * 1.05f

    /** Just outside what [from] can show, so the phone has to use [to]. The view stays nearly the same. */
    val zoom = from.zoom * 0.985f

    /**
     * Whether the thing in focus is too near for [from], or null when this picture cannot tell. [focus] is in
     * dioptres. Close-ups end a good deal further away than they begin, so that the lens does not go back and forth.
     */
    fun isClose(lens: Lens?, focus: Float?, zoom: Float, isOn: Boolean): Boolean? = when {
        lens == null || focus == null -> null
        isOn && lens == to -> focus >= from.closestFocus * tuning.closeUntil
        isOn -> null
        zoom !in zooms || lens != from -> false
        else -> focus >= from.closestFocus * tuning.closeFrom
    }

    companion object {
        /** Null if no wider lens focuses clearly closer, or a lens does not say how far away its focus is. */
        fun of(lenses: List<Lens>, tuning: CameraTuning = CameraTuning.GENERAL): CloseUp? {
            val from = lenses.find { it.zoom in 0.95f..1.05f && it.closestFocus > 0f && it.measuresFocus } ?: return null
            val to = lenses.filter { it.zoom < 0.95f && it.measuresFocus && it.closestFocus >= 1.5f * from.closestFocus }
                .maxByOrNull { it.closestFocus } ?: return null
            return CloseUp(from, to, tuning)
        }
    }
}

/** Changes its mind only after hearing the same for a while, so a passing shadow or a focus search changes nothing. */
internal class SteadyAnswer(private val onMs: Long, private val offMs: Long) {
    var value = false
        private set
    private var since: Long? = null

    /** Null means this picture cannot tell. */
    fun update(answer: Boolean?, nowMs: Long): Boolean {
        if (answer == null || answer == value) {
            since = null
        } else {
            val start = since ?: nowMs.also { since = it }
            if (nowMs - start >= if (answer) onMs else offMs) {
                value = answer
                since = null
            }
        }
        return value
    }

    fun reset(to: Boolean = false) {
        value = to
        since = null
    }
}
