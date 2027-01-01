package app.darkloom.video

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.darkloom.core.Look
import kotlin.math.roundToInt

private enum class Panel { SPEED, VOLUME, LOOK, MUSIC, STYLE }

/** The buttons under the timeline. What they offer follows what is selected. */
@Composable
internal fun Tools(model: VideoEditorModel, edit: VideoEdit, onAddVideo: () -> Unit, onAddMusic: () -> Unit) {
    val caption = edit.captions.firstOrNull { it.id == model.selected }
    // Without a selection, the clip tools act on the clip under the playhead.
    val clip = edit.clip(model.selected ?: 0) ?: edit.clipAt(model.positionMs) ?: return
    var panel by remember { mutableStateOf<Panel?>(null) }
    var writing by remember { mutableStateOf<Caption?>(null) }
    var stickers by remember { mutableStateOf(false) }
    fun toggle(wanted: Panel) {
        panel = if (panel == wanted) null else wanted
    }

    val open = panel?.takeIf { (it == Panel.STYLE) == (caption != null) }
    if (open != null) {
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
                .heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            when (open) {
                Panel.SPEED -> SpeedPanel(clip) { speed ->
                    model.changeTiming(edit.change(clip.id) { it.copy(speed = speed) })
                }
                Panel.VOLUME -> PercentSlider("Volume", clip.volume, model::endGesture) { volume ->
                    model.change(edit.change(clip.id) { it.copy(volume = volume) }, gesture = "volume ${clip.id}")
                }
                Panel.LOOK -> LookPanel(model, edit, clip)
                Panel.MUSIC -> MusicPanel(model, edit, onAddMusic) { panel = null }
                Panel.STYLE -> caption?.let { StylePanel(model, edit, it) }
            }
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp)) {
        if (caption != null) {
            if (!caption.sticker) {
                Tool(R.drawable.video_text, "Edit text") { writing = caption }
                Tool(R.drawable.video_look, "Style", on = open == Panel.STYLE) { toggle(Panel.STYLE) }
            }
            Tool(R.drawable.video_trim_start, "Start here", model.positionMs < caption.endMs - Clip.MIN_MS) {
                model.change(edit.changeCaption(caption.id) { it.copy(startMs = model.positionMs) })
            }
            Tool(R.drawable.video_trim_end, "End here", model.positionMs > caption.startMs + Clip.MIN_MS) {
                model.change(edit.changeCaption(caption.id) { it.copy(endMs = model.positionMs) })
            }
            Tool(R.drawable.video_delete, "Delete") { model.change(edit.removeCaption(caption.id)) }
            return@Row
        }
        val at = edit.clips.indexOf(clip)
        val start = edit.startOf(clip.id)
        val inside = model.positionMs in start + Clip.MIN_MS..start + clip.durationMs - Clip.MIN_MS
        Tool(R.drawable.video_split, "Split", edit.canSplit(model.positionMs)) { model.split() }
        Tool(R.drawable.video_trim_start, "Start here", inside) {
            model.change(edit.trimStart(clip.id, checkNotNull(edit.sourceTimeAt(model.positionMs))))
            // The frame that was under the playhead is now the clip's first.
            model.seek(start)
        }
        Tool(R.drawable.video_trim_end, "End here", inside) {
            model.change(edit.trimEnd(clip.id, checkNotNull(edit.sourceTimeAt(model.positionMs))))
        }
        Tool(R.drawable.video_speed, "Speed", on = open == Panel.SPEED) { toggle(Panel.SPEED) }
        Tool(R.drawable.video_volume, "Volume", on = open == Panel.VOLUME) { toggle(Panel.VOLUME) }
        Tool(R.drawable.video_look, "Look", on = open == Panel.LOOK) { toggle(Panel.LOOK) }
        Tool(R.drawable.video_text, "Text") { writing = Caption("", y = 0.8f) }
        Tool(R.drawable.video_sticker, "Sticker") { stickers = true }
        Tool(R.drawable.video_music, "Music", on = open == Panel.MUSIC) {
            if (edit.music == null) onAddMusic() else toggle(Panel.MUSIC)
        }
        Tool(R.drawable.video_add, "Add video", onClick = onAddVideo)
        if (edit.clips.size > 1) {
            Tool(R.drawable.video_earlier, "Earlier", at > 0) { model.moveClip(edit, clip, -1) }
            Tool(R.drawable.video_later, "Later", at < edit.clips.lastIndex) { model.moveClip(edit, clip, 1) }
            Tool(R.drawable.video_delete, "Delete") { model.change(edit.remove(clip.id)) }
        }
    }

    writing?.let { old ->
        TextDialog(old.text, onDismiss = { writing = null }) { text ->
            if (old.id == 0L) {
                model.addCaption(edit, old.copy(text = text))
            } else {
                model.change(edit.changeCaption(old.id) { it.copy(text = text) })
            }
            writing = null
        }
    }
    if (stickers) {
        StickerDialog(onDismiss = { stickers = false }) {
            model.addCaption(edit, Caption(it, size = 0.25f, sticker = true))
            stickers = false
        }
    }
}

private fun VideoEditorModel.addCaption(edit: VideoEdit, caption: Caption) {
    pause()
    val new = edit.addCaption(caption, positionMs)
    change(new)
    selected = new.captions.last().id
}

private fun VideoEditorModel.moveClip(edit: VideoEdit, clip: Clip, by: Int) {
    selected = clip.id
    changeTiming(edit.move(clip.id, by))
}

@Composable
private fun Tool(icon: Int, label: String, enabled: Boolean = true, on: Boolean = false, onClick: () -> Unit) {
    val colour = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Column(
        Modifier.clip(MaterialTheme.shapes.small)
            .clickable(enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.38f)
            .widthIn(min = 64.dp).padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(painterResource(icon), null, tint = colour)
        Text(label, color = colour, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun SpeedPanel(clip: Clip, onPick: (Float) -> Unit) {
    Chips {
        for (speed in Clip.SPEEDS) {
            FilterChip(clip.speed == speed, { onPick(speed) }, { Text("${speed.toString().removeSuffix(".0")}×") })
        }
    }
}

@Composable
private fun LookPanel(model: VideoEditorModel, edit: VideoEdit, clip: Clip) {
    val look = clip.look
    fun set(new: Look, name: String?) =
        model.change(edit.change(clip.id) { it.copy(look = new) }, gesture = name?.let { "$it ${clip.id}" })
    FilterRow(clip, model::frame) { set(it, null) }
    look.filter?.let { filter ->
        PercentSlider("Strength", filter.strength, model::endGesture) { set(look.copy(filter = filter.copy(strength = it)), "strength") }
    }
    Row {
        TextButton(onClick = { set(Look.NEUTRAL, null) }, enabled = look != Look.NEUTRAL) { Text("Reset") }
        if (edit.clips.size > 1) {
            TextButton(onClick = { model.change(edit.copy(clips = edit.clips.map { it.copy(look = look) })) }) {
                Text("Use on all clips")
            }
        }
    }
    LabelledSlider("Exposure", look.exposure, -2f..2f, model::endGesture) { set(look.copy(exposure = it), "exposure") }
    LabelledSlider("Contrast", look.contrast, -1f..1f, model::endGesture) { set(look.copy(contrast = it), "contrast") }
    LabelledSlider("Highlights", look.highlights, -1f..1f, model::endGesture) { set(look.copy(highlights = it), "highlights") }
    LabelledSlider("Shadows", look.shadows, -1f..1f, model::endGesture) { set(look.copy(shadows = it), "shadows") }
    LabelledSlider("Colour", look.saturation, -1f..1f, model::endGesture) { set(look.copy(saturation = it), "saturation") }
    LabelledSlider("Vibrance", look.vibrance, -1f..1f, model::endGesture) { set(look.copy(vibrance = it), "vibrance") }
    LabelledSlider("Warmth", look.temperature, -1f..1f, model::endGesture) { set(look.copy(temperature = it), "temperature") }
    LabelledSlider("Tint", look.tint, -1f..1f, model::endGesture) { set(look.copy(tint = it), "tint") }
}

@Composable
private fun MusicPanel(model: VideoEditorModel, edit: VideoEdit, onReplace: () -> Unit, onRemoved: () -> Unit) {
    val music = edit.music ?: return
    Text(music.name, maxLines = 1, style = MaterialTheme.typography.labelLarge)
    PercentSlider("Volume", music.volume, model::endGesture) {
        model.change(edit.copy(music = music.copy(volume = it)), gesture = "music")
    }
    Row {
        TextButton(onClick = onReplace) { Text("Choose other music") }
        TextButton(
            onClick = {
                model.change(edit.copy(music = null))
                onRemoved()
            },
        ) { Text("Remove") }
    }
}

private val COLOURS = mapOf(
    "White" to 0xFFFFFFFF, "Black" to 0xFF000000, "Yellow" to 0xFFFFD54F, "Red" to 0xFFFF5252,
    "Pink" to 0xFFFF80AB, "Blue" to 0xFF40C4FF, "Green" to 0xFF69F0AE,
)

@Composable
private fun StylePanel(model: VideoEditorModel, edit: VideoEdit, caption: Caption) {
    LabelledSlider("Size", caption.size, 0.03f..0.4f, model::endGesture) { size ->
        model.change(edit.changeCaption(caption.id) { it.copy(size = size) }, gesture = "size ${caption.id}")
    }
    Chips {
        FilterChip(
            caption.box, { model.change(edit.changeCaption(caption.id) { it.copy(box = !it.box) }) },
            { Text("Background") },
        )
        for ((name, value) in COLOURS) {
            val picked = caption.colour == value.toInt()
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .clickable(role = Role.RadioButton) {
                        model.change(edit.changeCaption(caption.id) { it.copy(colour = value.toInt()) })
                    }
                    .semantics {
                        contentDescription = name
                        selected = picked
                    }
                    .padding(8.dp)
                    .background(Color(value), CircleShape)
                    .border(
                        if (picked) 3.dp else 1.dp,
                        if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        CircleShape,
                    ),
            )
        }
    }
}

@Composable
private fun Chips(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun PercentSlider(label: String, value: Float, onDone: () -> Unit, onChange: (Float) -> Unit) =
    LabelledSlider(label, value, 0f..1f, onDone, onChange)

@Composable
private fun LabelledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onDone: () -> Unit,
    onChange: (Float) -> Unit,
) {
    val plain = MaterialTheme.colorScheme.secondaryContainer
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(80.dp), style = MaterialTheme.typography.labelLarge)
        Slider(
            value, onChange, Modifier.weight(1f).semantics { contentDescription = label },
            valueRange = range, onValueChangeFinished = onDone,
            // Filling a slider from the left would make a zero in the middle look like half.
            colors = if (range.start < 0) SliderDefaults.colors(activeTrackColor = plain, inactiveTrackColor = plain) else SliderDefaults.colors(),
        )
        Text("${(value * 100).roundToInt()}", Modifier.width(48.dp).padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun TextDialog(old: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue(old, TextRange(old.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onDone(text.text.trim()) }, enabled = text.text.isNotBlank()) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = { OutlinedTextField(text, { text = it }, Modifier.focusRequester(focus), label = { Text("Text") }) },
    )
}

private val STICKERS = listOf(
    "😀", "😂", "😍", "🥳", "😎", "😭", "😱", "🤔", "👍", "👏", "🙌", "💪",
    "❤️", "🔥", "✨", "🎉", "⭐", "🌈", "☀️", "🌙", "🎂", "🎁", "🎵", "📍",
    "🐶", "🐱", "🌸", "🌴", "🍕", "☕", "✈️", "⚽", "🏆", "💯", "✅", "➡️",
)

@Composable
private fun StickerDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Stickers") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (line in STICKERS.chunked(4)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                        for (sticker in line) {
                            Text(sticker, Modifier.clip(CircleShape).clickable { onPick(sticker) }.padding(10.dp), fontSize = 32.sp)
                        }
                    }
                }
            }
        },
    )
}
