package app.darkloom.camera

import androidx.camera.video.Quality
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.darkloom.design.Choice
import app.darkloom.design.SlimSlider
import app.darkloom.design.scrollSideways
import kotlin.math.roundToInt

private val QUALITY_NAMES = listOf(
    Quality.UHD to "4K", Quality.FHD to "1080p", Quality.HD to "720p", Quality.SD to "480p",
)

/** A row of switches that another part of the app adds to the camera controls. */
class ControlRow(val label: String, val switches: List<ControlSwitch>)

/** [isOn] is false for a button that only does something. */
class ControlSwitch(val label: String, val isOn: Boolean, val onClick: () -> Unit)

/** Timer, grid, video size and everything that can be set by hand. Hides what the camera lacks. */
@Composable
internal fun ControlPanel(
    model: CameraModel,
    timer: Int,
    onTimer: (Int) -> Unit,
    enabled: Boolean,
    more: List<ControlRow>,
) {
    val features = model.features
    val limits = features.manual
    val manual = model.manual
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 12.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f), MaterialTheme.shapes.large)
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Choices("Timer") {
            for (seconds in listOf(0, 3, 10)) {
                Choice(if (seconds == 0) "Off" else "$seconds s", timer == seconds, enabled) { onTimer(seconds) }
            }
        }
        Choices("Grid") {
            for (grid in Grid.entries) Choice(grid.label, model.guides.grid == grid) { model.guides.grid = grid }
        }
        Choices("Guides") {
            Choice("Level", model.guides.level) { model.guides.level = !model.guides.level }
            Choice("3D phone", model.guides.holding) { model.showHoldingGuide(!model.guides.holding) }
        }
        if (model.sceneModes.isNotEmpty()) {
            Choices("Automatic") {
                for (scene in model.sceneModes) {
                    val on = model.isAutomatic(scene)
                    Choice(scene.label, on, enabled && !model.takingPhoto) { model.setAutomatic(scene, !on) }
                }
            }
        }
        if (model.mode == CameraMode.PHOTO && features.hasRaw) {
            Choices("Save as") {
                Choice("JPEG", !model.raw, enabled && !model.takingPhoto) { model.saveRaw(false) }
                Choice("RAW + JPEG", model.raw, enabled && !model.takingPhoto) { model.saveRaw(true) }
            }
        }
        if (model.mode == CameraMode.VIDEO) {
            // The camera may lack the chosen size. CameraModel then records the next smaller one, or else larger.
            val sizes = QUALITY_NAMES.map { it.first }
            val chosen = sizes.indexOf(model.quality)
            val used = sizes.drop(chosen).firstOrNull { it in features.qualities }
                ?: sizes.take(chosen).lastOrNull { it in features.qualities }
            Choices("Size") {
                for ((quality, name) in QUALITY_NAMES) {
                    if (quality in features.qualities) {
                        Choice(name, quality == used, enabled) { model.pickQuality(quality) }
                    }
                }
            }
        }

        model.lens?.let { lens ->
            Choices("Lens") { Text(lens.label, color = Color.White, style = MaterialTheme.typography.bodyMedium) }
        }

        Choices("Volume keys") {
            for (use in VolumeKeys.entries) {
                Choice(use.label, model.volumeKeys == use) { model.pickVolumeKeys(use) }
            }
        }

        for (row in more) {
            Choices(row.label) {
                for (switch in row.switches) Choice(switch.label, switch.isOn, enabled && !model.takingPhoto, switch.onClick)
            }
        }

        val exposure = manual.exposure
        val steps = features.exposureSteps
        if (exposure == null && steps.first < steps.last) {
            LabelledSlider(
                "Brightness", "%+.1f".format(model.exposureStep * features.stopsPerStep),
                model.exposureStep.toFloat(), steps.first.toFloat()..steps.last.toFloat(),
            ) { model.setExposure(it.roundToInt()) }
        }
        val hasManual = limits.hasExposure || limits.closestFocus != null || limits.whiteBalances.isNotEmpty()
        if (hasManual) {
            // Most photos need none of these, so they stay out of the way until asked for.
            var showManual by rememberSaveable { mutableStateOf(manual != ManualSettings()) }
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                    .toggleable(showManual, role = Role.Switch) {
                        showManual = it
                        // Hidden settings must not go on changing photos.
                        if (!it) model.change(ManualSettings())
                    }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Manual controls", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.labelLarge)
                Switch(showManual, null)
            }
            if (showManual) ManualPanel(model)
        }
    }
}

@Composable
private fun ManualPanel(model: CameraModel) {
    val limits = model.features.manual
    val manual = model.manual
    val exposure = manual.exposure
    val iso = limits.iso
    val shutter = limits.shutterNs
    if (iso != null && shutter != null) {
        Choices("Exposure") {
            Choice("Auto", exposure == null) { model.change(manual.copy(exposure = null)) }
            Choice("Manual", exposure != null) { if (exposure == null) model.startManualExposure() }
        }
        if (exposure != null) {
            LabelledSlider(
                "ISO", "${exposure.iso}",
                StopScale.toPosition(exposure.iso.toDouble(), iso.first.toDouble(), iso.last.toDouble()),
            ) { model.change(manual.copy(exposure = exposure.copy(iso = isoAt(it, iso)))) }
            LabelledSlider(
                "Shutter", shutterLabel(exposure.shutterNs),
                StopScale.toPosition(
                    exposure.shutterNs.toDouble(), shutter.first.toDouble(), shutter.last.toDouble(),
                ),
            ) { model.change(manual.copy(exposure = exposure.copy(shutterNs = shutterAt(it, shutter)))) }
        }
    }
    // Each lens has its own closest distance.
    limits.closestFocus?.let { widest -> model.lens?.closestFocus?.takeIf { it > 0f } ?: widest }?.let { closest ->
        Choices("Focus") {
            Choice("Auto", manual.focus == null) { model.change(manual.copy(focus = null)) }
            Choice("Manual", manual.focus != null) {
                if (manual.focus == null) model.change(manual.copy(focus = 0f))
            }
        }
        manual.focus?.let { focus ->
            LabelledSlider("Distance", if (focus < 0.05f) "Far" else "%.2f m".format(1 / focus), focus, 0f..closest) {
                model.change(manual.copy(focus = it))
            }
        }
    }
    if (limits.whiteBalances.isNotEmpty()) {
        Choices("White") {
            Choice("Auto", manual.whiteBalance == null) { model.change(manual.copy(whiteBalance = null)) }
            for ((value, name) in WHITE_BALANCES) {
                if (value in limits.whiteBalances) {
                    Choice(name, manual.whiteBalance == value) { model.change(manual.copy(whiteBalance = value)) }
                }
            }
        }
    }
}

/** Grows with the text size, so that no label is broken in the middle of a word. */
@Composable
private fun labelWidth() = 84.dp * LocalDensity.current.fontScale

@Composable
private fun Choices(label: String, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().scrollSideways(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.width(labelWidth()), color = Color.White, style = MaterialTheme.typography.labelLarge)
        content()
    }
}

@Composable
private fun LabelledSlider(
    label: String,
    value: String,
    position: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(labelWidth()), color = Color.White, style = MaterialTheme.typography.labelLarge)
        SlimSlider(label, position, onChange, Modifier.weight(1f), range, origin = if (range.start < 0) 0f else range.start)
        Text(
            value, Modifier.width(72.dp * LocalDensity.current.fontScale).padding(start = 8.dp),
            color = Color.White, maxLines = 1, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End,
        )
    }
}
