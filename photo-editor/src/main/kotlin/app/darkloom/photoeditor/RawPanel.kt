package app.darkloom.photoeditor

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import app.darkloom.core.RawSettings
import app.darkloom.engine.RawPhoto
import java.util.Locale
import kotlin.math.roundToInt

/** Settings that work on the sensor's own data, which holds far more light and colour than a finished photo. */
@Composable
internal fun RawPanel(model: EditorModel, photo: RawPhoto) = Column {
    val raw = model.edit.raw
    val neutral = RawSettings()
    Setting("Exposure", raw.exposure, model, -4f..4f, show = { String.format(Locale.getDefault(), "%.1f", it) }) {
        withRaw { copy(exposure = it) }
    }
    // The camera's own white balance is kept as "not set", so it stays exact.
    val kelvin = warmth(photo.asShot.kelvin.toFloat())
    Setting("Warmth", raw.kelvin?.let(::warmth) ?: kelvin, model, WARMTH, kelvin, show = { "${(kelvin(it) / 50).roundToInt() * 50} K" }) {
        withRaw { copy(kelvin = if (it == kelvin) null else kelvin(it)) }
    }
    val tint = photo.asShot.tint.toFloat().coerceIn(TINT)
    Setting("Tint", raw.tint ?: tint, model, TINT, tint, show = { "${it.roundToInt()}" }) {
        withRaw { copy(tint = if (it == tint) null else it) }
    }
    Setting("Less noise", raw.noise, model, 0f..1f, neutral.noise) { withRaw { copy(noise = it) } }
    Setting("Sharpness", raw.sharpness, model, 0f..1f, neutral.sharpness) { withRaw { copy(sharpness = it) } }
}

private inline fun Edit.withRaw(change: RawSettings.() -> RawSettings) = copy(raw = raw.change())

/** Even steps of one over kelvin look even to the eye. Negative, so that warmer pictures are to the right. */
private fun warmth(kelvin: Float) = (-1e6f / kelvin).coerceIn(WARMTH)
private fun kelvin(warmth: Float) = -1e6f / warmth

private val WARMTH = -1e6f / 2000..-1e6f / 12000
private val TINT = -100f..100f
