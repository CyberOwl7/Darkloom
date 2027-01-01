package app.darkloom.video

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.darkloom.core.Look
import app.darkloom.design.Choice
import app.darkloom.design.ColourDots
import app.darkloom.design.SliderRow
import app.darkloom.design.ToolButton
import app.darkloom.design.scrollSideways

private enum class Panel { SPEED, VOLUME, FILTERS, LIGHT, COLOUR, MUSIC, STYLE }

/** The buttons under the [timeline]. What they offer follows what is selected. */
@Composable
internal fun ColumnScope.Tools(
    model: VideoEditorModel,
    edit: VideoEdit,
    wide: Boolean,
    timeline: @Composable () -> Unit,
    onAddVideo: () -> Unit,
    onAddMusic: () -> Unit,
) {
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
    // A screen on its side is too low for both the timeline and a panel.
    if (!wide || open == null) timeline()
    if (open != null || wide) {
        Column(
            // On a wide screen the space is there anyway, and filling it keeps the tools at the bottom.
            Modifier.weight(1f, fill = wide).heightIn(max = if (wide) Dp.Unspecified else PANEL)
                .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
        ) {
            when (open) {
                Panel.SPEED -> SpeedPanel(clip) { speed ->
                    model.changeTiming(edit.change(clip.id) { it.copy(speed = speed) })
                }
                Panel.VOLUME -> {
                    fun set(volume: Float, gesture: Any?) = model.change(edit.change(clip.id) { it.copy(volume = volume) }, gesture)
                    Setting(model, "Volume", clip.volume, 0f..1f, neutral = 1f, onReset = { set(1f, null) }) {
                        set(it, "volume ${clip.id}")
                    }
                }
                Panel.FILTERS -> FilterPanel(model, edit, clip)
                Panel.LIGHT -> LightPanel(model, edit, clip)
                Panel.COLOUR -> ColourPanel(model, edit, clip)
                Panel.MUSIC -> MusicPanel(model, edit, onAddMusic) { panel = null }
                Panel.STYLE -> caption?.let { StylePanel(model, edit, it) }
                null -> Unit
            }
        }
    }
    Row(Modifier.scrollSideways().padding(horizontal = 8.dp)) {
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
        Tool(R.drawable.video_speed, "Speed", on = open == Panel.SPEED) { toggle(Panel.SPEED) }
        Tool(R.drawable.video_volume, "Volume", on = open == Panel.VOLUME) { toggle(Panel.VOLUME) }
        Tool(R.drawable.video_filters, "Filters", on = open == Panel.FILTERS) { toggle(Panel.FILTERS) }
        Tool(R.drawable.video_light, "Light", on = open == Panel.LIGHT) { toggle(Panel.LIGHT) }
        Tool(R.drawable.video_colour, "Colour", on = open == Panel.COLOUR) { toggle(Panel.COLOUR) }
        Tool(R.drawable.video_text, "Text") { writing = Caption("", y = 0.8f) }
        Tool(R.drawable.video_sticker, "Sticker") { stickers = true }
        Tool(R.drawable.video_music, "Music", on = open == Panel.MUSIC) {
            if (edit.music == null) onAddMusic() else toggle(Panel.MUSIC)
        }
        Tool(R.drawable.video_add, "Add video", onClick = onAddVideo)
        Tool(R.drawable.video_trim_start, "Start here", inside) {
            model.change(edit.trimStart(clip.id, checkNotNull(edit.sourceTimeAt(model.positionMs))))
            // The frame that was under the playhead is now the clip's first.
            model.seek(start)
        }
        Tool(R.drawable.video_trim_end, "End here", inside) {
            model.change(edit.trimEnd(clip.id, checkNotNull(edit.sourceTimeAt(model.positionMs))))
        }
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

/** Space at the sides of a panel. Rows that scroll go past it, to the edge of the screen. */
internal val SIDE = 20.dp

/** Enough for four sliders. */
private val PANEL = 208.dp

/** Narrow enough that most phones show half of a seventh tool, so that people see there are more. */
@Composable
private fun Tool(icon: Int, label: String, enabled: Boolean = true, on: Boolean = false, onClick: () -> Unit) =
    ToolButton(icon, label, Modifier.padding(horizontal = 4.dp).widthIn(min = 54.dp), enabled = enabled, isOn = on, onClick = onClick)

@Composable
private fun SpeedPanel(clip: Clip, onPick: (Float) -> Unit) {
    Choices {
        for (speed in Clip.SPEEDS) {
            Choice("${speed.toString().removeSuffix(".0")}×", clip.speed == speed) { onPick(speed) }
        }
    }
}

private fun VideoEditorModel.setLook(edit: VideoEdit, clip: Clip, look: Look, gesture: String? = null) =
    change(edit.change(clip.id) { it.copy(look = look) }, gesture?.let { "$it ${clip.id}" })

@Composable
private fun FilterPanel(model: VideoEditorModel, edit: VideoEdit, clip: Clip) {
    val look = clip.look
    FilterRow(clip, model::frame) { model.setLook(edit, clip, it) }
    look.filter?.let { filter ->
        LookSetting(model, edit, clip, "Strength", filter.strength, 0f..1f, neutral = 1f) {
            copy(filter = filter.copy(strength = it))
        }
    }
    Row(Modifier.padding(horizontal = SIDE - 12.dp)) {
        TextButton(onClick = { model.setLook(edit, clip, Look.NEUTRAL) }, enabled = look != Look.NEUTRAL) { Text("Reset look") }
        if (edit.clips.size > 1) {
            TextButton(onClick = { model.change(edit.copy(clips = edit.clips.map { it.copy(look = look) })) }) {
                Text("Use on all clips")
            }
        }
    }
}

// The same settings in the same places as in the photo editor.

@Composable
private fun LightPanel(model: VideoEditorModel, edit: VideoEdit, clip: Clip) {
    val look = clip.look
    LookSetting(model, edit, clip, "Exposure", look.exposure, -2f..2f) { copy(exposure = it) }
    LookSetting(model, edit, clip, "Contrast", look.contrast) { copy(contrast = it) }
    LookSetting(model, edit, clip, "Highlights", look.highlights) { copy(highlights = it) }
    LookSetting(model, edit, clip, "Shadows", look.shadows) { copy(shadows = it) }
}

@Composable
private fun ColourPanel(model: VideoEditorModel, edit: VideoEdit, clip: Clip) {
    val look = clip.look
    LookSetting(model, edit, clip, "Warmth", look.temperature) { copy(temperature = it) }
    LookSetting(model, edit, clip, "Tint", look.tint) { copy(tint = it) }
    LookSetting(model, edit, clip, "Vibrance", look.vibrance) { copy(vibrance = it) }
    LookSetting(model, edit, clip, "Saturation", look.saturation) { copy(saturation = it) }
}

@Composable
private fun LookSetting(
    model: VideoEditorModel,
    edit: VideoEdit,
    clip: Clip,
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = -1f..1f,
    neutral: Float = 0f,
    with: Look.(Float) -> Look,
) = Setting(model, title, value, range, neutral, onReset = { model.setLook(edit, clip, clip.look.with(neutral)) }) {
    model.setLook(edit, clip, clip.look.with(it), title)
}

@Composable
private fun MusicPanel(model: VideoEditorModel, edit: VideoEdit, onReplace: () -> Unit, onRemoved: () -> Unit) {
    val music = edit.music ?: return
    Text(
        music.name, Modifier.padding(horizontal = SIDE, vertical = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
    )
    Setting(model, "Volume", music.volume, 0f..1f) {
        model.change(edit.copy(music = music.copy(volume = it)), gesture = "music")
    }
    Row(Modifier.padding(horizontal = SIDE - 12.dp)) {
        TextButton(onClick = onReplace) { Text("Choose other music") }
        TextButton(
            onClick = {
                model.change(edit.copy(music = null))
                onRemoved()
            },
        ) { Text("Remove") }
    }
}

private val COLOURS = listOf(
    "White" to 0xFFFFFFFF, "Black" to 0xFF000000, "Yellow" to 0xFFFFD54F, "Red" to 0xFFFF5252,
    "Pink" to 0xFFFF80AB, "Blue" to 0xFF40C4FF, "Green" to 0xFF69F0AE,
).map { (name, value) -> name to value.toInt() }

@Composable
private fun StylePanel(model: VideoEditorModel, edit: VideoEdit, caption: Caption) {
    Setting(model, "Size", caption.size, 0.03f..0.4f) { size ->
        model.change(edit.changeCaption(caption.id) { it.copy(size = size) }, gesture = "size ${caption.id}")
    }
    Choices {
        Choice("Background", caption.box) { model.change(edit.changeCaption(caption.id) { it.copy(box = !it.box) }) }
        ColourDots(COLOURS, caption.colour) { colour ->
            model.change(edit.changeCaption(caption.id) { it.copy(colour = colour) })
        }
    }
}

@Composable
private fun Choices(content: @Composable () -> Unit) {
    Row(
        Modifier.scrollSideways().padding(horizontal = SIDE),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** One setting. With [onReset], tapping its number puts it back to [neutral]. */
@Composable
private fun Setting(
    model: VideoEditorModel,
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    neutral: Float = 0f,
    onReset: (() -> Unit)? = null,
    onChange: (Float) -> Unit,
) = SliderRow(
    title, value, onChange, model::endGesture, Modifier.padding(horizontal = SIDE), range, neutral, onReset = onReset,
)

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
