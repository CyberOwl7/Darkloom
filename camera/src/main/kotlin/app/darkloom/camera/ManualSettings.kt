package app.darkloom.camera

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What the user has taken over from the camera. Null means automatic. */
data class ManualSettings(
    val exposure: Exposure? = null,
    /** In dioptres (1 / metres), so 0 is infinity. */
    val focus: Float? = null,
    /** One of Camera2's `CONTROL_AWB_MODE_*` values. */
    val whiteBalance: Int? = null,
) {
    /** ISO and shutter time go together: Camera2 turns automatic exposure off for both at once. */
    data class Exposure(val iso: Int, val shutterNs: Long)
}

/** What one camera can do by hand. A null range means the phone does not offer that control. */
data class ManualLimits(
    val iso: IntRange? = null,
    val shutterNs: LongRange? = null,
    val closestFocus: Float? = null,
    val whiteBalances: List<Int> = emptyList(),
) {
    val hasExposure get() = iso != null && shutterNs != null

    /** A starting point for manual exposure, held inside what the camera allows. */
    fun clamp(exposure: ManualSettings.Exposure) = ManualSettings.Exposure(
        iso = iso?.let { exposure.iso.coerceIn(it) } ?: exposure.iso,
        shutterNs = shutterNs?.let { exposure.shutterNs.coerceIn(it) } ?: exposure.shutterNs,
    )
}

/** Longer exposures would freeze the preview for as long as they last. */
const val LONGEST_SHUTTER_NS = 1_000_000_000L

/**
 * Maps a 0 to 1 slider onto a range in equal steps of light, so each part of the slider changes the
 * picture by the same number of stops.
 */
object StopScale {
    fun toValue(position: Float, low: Double, high: Double): Double =
        low * (high / low).pow(position.coerceIn(0f, 1f).toDouble())

    fun toPosition(value: Double, low: Double, high: Double): Float =
        if (high <= low) 0f else (ln(value / low) / ln(high / low)).toFloat().coerceIn(0f, 1f)
}

fun shutterAt(position: Float, range: LongRange): Long =
    StopScale.toValue(position, range.first.toDouble(), range.last.toDouble()).roundToLong().coerceIn(range)

fun isoAt(position: Float, range: IntRange): Int =
    StopScale.toValue(position, range.first.toDouble(), range.last.toDouble()).roundToInt().coerceIn(range)

/** Shutter time the way cameras write it, such as 1/250 or 0.5s. */
fun shutterLabel(ns: Long): String {
    val seconds = ns / 1e9
    return if (seconds >= 0.3) "%.1fs".format(seconds) else "1/${(1 / seconds).roundToInt()}"
}

/** Zoom steps to offer as buttons: the widest view, 1x, then round steps the camera can reach. */
fun zoomSteps(min: Float, max: Float): List<Float> = buildList {
    if (min < 0.95f) add(min)
    add(1f)
    for (step in listOf(2f, 5f, 10f)) if (step <= max) add(step)
}

fun zoomLabel(zoom: Float): String =
    if (abs(zoom - zoom.roundToInt()) < 0.05f) "${zoom.roundToInt()}x" else "%.1fx".format(zoom)

fun durationLabel(ns: Long): String {
    val seconds = ns / 1_000_000_000
    return if (seconds >= 3600) {
        "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        "%d:%02d".format(seconds / 60, seconds % 60)
    }
}
