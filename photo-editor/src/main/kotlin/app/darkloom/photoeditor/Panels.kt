package app.darkloom.photoeditor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.darkloom.core.Curve
import app.darkloom.core.Curves
import app.darkloom.core.Filters
import app.darkloom.core.Framing
import app.darkloom.core.Look
import app.darkloom.core.NamedLook
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** One setting. Tapping its number puts it back to the middle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Setting(
    title: String,
    value: Float,
    model: EditorModel,
    range: ClosedFloatingPointRange<Float> = -1f..1f,
    neutral: Float = 0f,
    show: (Float) -> String = { "${(it * 100).roundToInt()}" },
    set: Edit.(Float) -> Edit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Grows with the text size, so that no title is broken in the middle of a word.
        val fontScale = LocalDensity.current.fontScale
        val titleWidth = 84.dp * fontScale
        val interactions = remember { MutableInteractionSource() }
        val state = remember(range) { SliderState(value, trackRange = range) }
        state.value = value
        Text(title, Modifier.width(titleWidth), style = MaterialTheme.typography.labelLarge)
        Slider(
            state = state,
            onValueChange = { new -> model.drag { set(new) } },
            onValueChangeFinished = model::settle,
            // The gap keeps a finger on the far end of the slider off the reset button.
            modifier = Modifier.weight(1f).padding(end = 8.dp).semantics { contentDescription = title },
            interactionSource = interactions,
            // Room around the handle, so that it can also be held by its outer side at both ends.
            thumb = { SliderDefaults.Thumb(interactions, Modifier.padding(horizontal = 5.dp)) },
            // The room above is part of the gap beside the handle, which stays as wide as usual.
            track = { SliderDefaults.Track(it, thumbTrackGapSize = 1.dp) },
        )
        TextButton(
            onClick = { model.change { set(neutral) } },
            enabled = value != neutral,
            // Wider for large text, so that the end of the number is not cut off.
            modifier = Modifier.width(maxOf(72.dp, 48.dp * fontScale)).semantics { contentDescription = "Reset $title" },
            contentPadding = PaddingValues(horizontal = 4.dp),
        ) { Text(show(value), maxLines = 1) }
    }
}

@Composable
internal fun LightPanel(model: EditorModel) = Column {
    val look = model.edit.look
    Setting("Exposure", look.exposure, model, -2f..2f, show = { String.format(Locale.getDefault(), "%.1f", it) }) {
        withLook { copy(exposure = it) }
    }
    Setting("Contrast", look.contrast, model) { withLook { copy(contrast = it) } }
    Setting("Highlights", look.highlights, model) { withLook { copy(highlights = it) } }
    Setting("Shadows", look.shadows, model) { withLook { copy(shadows = it) } }
}

@Composable
internal fun ColourPanel(model: EditorModel) = Column {
    val look = model.edit.look
    Setting("Warmth", look.temperature, model) { withLook { copy(temperature = it) } }
    Setting("Tint", look.tint, model) { withLook { copy(tint = it) } }
    Setting("Vibrance", look.vibrance, model) { withLook { copy(vibrance = it) } }
    Setting("Saturation", look.saturation, model) { withLook { copy(saturation = it) } }
}

private inline fun Edit.withLook(change: Look.() -> Look) = copy(look = look.change())

/** The app's filters, which sit under the user's own settings, and the user's saved looks, which replace them. */
@Composable
internal fun FilterPanel(model: EditorModel) = Column {
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<NamedLook?>(null) }
    val look = model.edit.look
    val filter = look.filter
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Sample("None", model.original, isSelected = filter == null) { model.change { withLook { copy(filter = null) } } }
        }
        items(Filters.all, key = { "filter ${it.name}" }) { named ->
            Sample(named.name, model.samples[named.look], filter?.copy(strength = 1f) == named.look) {
                model.change { withLook { copy(filter = named.look) } }
            }
        }
        items(model.savedLooks, key = { "saved ${it.name}" }) { named ->
            Sample(named.name, model.samples[named.look], look == named.look) { model.change { copy(look = named.look) } }
        }
    }
    if (filter != null) {
        Setting("Strength", filter.strength, model, 0f..1f, neutral = 1f) {
            withLook { copy(filter = filter.copy(strength = it)) }
        }
    }
    Row {
        TextButton({ naming = true }, enabled = look != Look.NEUTRAL) { Text("Save this look") }
        val current = model.savedLooks.find { it.look == look }
        if (current != null) TextButton({ deleting = current }) { Text("Delete “${current.name}”") }
    }
    if (naming) {
        TextDialog("Save this look", "Name", "", "Save", singleLine = true, { naming = false }) { model.saveLook(it) }
    }
    deleting?.let { named ->
        ConfirmDialog(
            "Delete “${named.name}”?", "Photos you edited with it stay as they are.", "Delete",
            onDismiss = { deleting = null },
        ) { model.deleteLook(named) }
    }
}

@Composable
private fun Sample(name: String, picture: Bitmap?, isSelected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier.width(72.dp).selectable(isSelected, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val outline = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent
        Box(Modifier.size(72.dp).border(3.dp, outline, shape).padding(3.dp).clip(shape).background(Color.DarkGray)) {
            if (picture != null) {
                Image(
                    remember(picture) { picture.asImageBitmap() }, null, Modifier.size(72.dp),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}

private enum class Channel(
    val title: String,
    val colour: Color,
    val get: (Curves) -> Curve,
    val set: Curves.(Curve) -> Curves,
) {
    ALL("All", Color.White, Curves::all, { copy(all = it) }),
    RED("Red", Color(0xFFFF6B60), Curves::red, { copy(red = it) }),
    GREEN("Green", Color(0xFF6BD66B), Curves::green, { copy(green = it) }),
    BLUE("Blue", Color(0xFF70A5FF), Curves::blue, { copy(blue = it) }),
}

/** Dark tones are on the left. Dragging the line up brightens them, and dragging it down darkens them. */
@Composable
internal fun CurvePanel(
    model: EditorModel,
) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    var channel by remember { mutableStateOf(Channel.ALL) }
    var selected by remember(channel) { mutableIntStateOf(-1) }
    val curve = channel.get(model.edit.look.curves)
    fun Edit.with(curve: Curve) = withLook { copy(curves = channel.set(curves, curve)) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in Channel.entries) FilterChip(c == channel, { channel = c }, { Text(c.title) })
    }
    Canvas(
        Modifier.padding(12.dp).widthIn(max = 220.dp).aspectRatio(1f)
            .semantics { contentDescription = "${channel.title} curve" }
            .pointerInput(channel) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun x(at: Offset) = at.x / size.width
                    fun y(at: Offset) = 1 - at.y / size.height
                    val start = channel.get(model.edit.look.curves)
                    fun distance(i: Int) = hypot(
                        (start.points[i].x - x(down.position)) * size.width,
                        (start.points[i].y - y(down.position)) * size.height,
                    )
                    val near = start.points.indices.minBy(::distance)
                    val (from, index) = if (distance(near) < 24.dp.toPx()) {
                        start to near
                    } else {
                        start.add(x(down.position), start.at(x(down.position))) ?: return@awaitEachGesture
                    }
                    selected = index
                    val held = from.points[index]
                    trackDrag(down.position) { at ->
                        // The point follows the finger's movement, so touching it does not make it jump.
                        val moved = from.move(
                            index, held.x + x(at) - x(down.position), held.y + y(at) - y(down.position),
                        )
                        model.drag { with(moved) }
                    }
                    if (from != start && channel.get(model.edit.look.curves) == start) model.drag { with(from) }
                    model.settle()
                }
            },
    ) {
        val grid = Color.White.copy(alpha = 0.2f)
        for (i in 0..4) {
            drawLine(grid, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height))
            drawLine(grid, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4))
        }
        val line = Path()
        for (i in 0..64) {
            val x = i / 64f
            val y = size.height * (1 - curve.at(x))
            if (i == 0) line.moveTo(0f, y) else line.lineTo(size.width * x, y)
        }
        drawPath(line, channel.colour, style = Outline(2.dp.toPx()))
        curve.points.forEachIndexed { i, p ->
            val at = Offset(p.x * size.width, (1 - p.y) * size.height)
            drawCircle(channel.colour, (if (i == selected) 8.dp else 5.dp).toPx(), at)
        }
    }
    Row {
        TextButton(
            onClick = {
                model.change { with(curve.remove(selected)) }
                selected = -1
            },
            enabled = selected in 1 until curve.points.lastIndex,
        ) { Text("Remove point") }
        TextButton(
            onClick = {
                model.change { with(Curve()) }
                selected = -1
            },
            enabled = !curve.isStraight,
        ) { Text("Reset curve") }
    }
}

/** The shapes on offer, as width over height. Null lets the box take any shape, 0 is the photo's own. */
private val SHAPES = listOf<Pair<String, Float?>>(
    "Free" to null, "Original" to 0f, "Square" to 1f, "4:3" to 4 / 3f, "3:4" to 3 / 4f, "3:2" to 3 / 2f,
    "2:3" to 2 / 3f, "16:9" to 16 / 9f, "9:16" to 9 / 16f,
)

@Composable
internal fun CropPanel(model: EditorModel, aspect: Float?, onAspect: (Float?) -> Unit) = Column {
    val photo = model.original ?: return@Column
    val framing = model.edit.framing
    val frame = framing.frameAspect(photo.width, photo.height)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((title, shape) in SHAPES) {
            val wanted = if (shape == 0f) frame else shape
            FilterChip(
                selected = if (wanted == null) aspect == null else aspect != null && abs(aspect - wanted) < 0.001f,
                onClick = {
                    onAspect(wanted)
                    if (wanted != null) model.change { copy(framing = framing.cropTo(wanted, frame)) }
                },
                label = { Text(title) },
            )
        }
    }
    Setting("Straighten", framing.angle, model, -45f..45f, show = { String.format(Locale.getDefault(), "%.1f°", it) }) {
        copy(framing = this.framing.copy(angle = it))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton({
            model.change { copy(framing = framing.turned()) }
            onAspect(aspect?.let { 1 / it })
        }) { Icon(painterResource(R.drawable.photo_turn), "Turn right") }
        IconButton({ model.change { copy(framing = framing.flipped()) } }) {
            Icon(painterResource(R.drawable.photo_flip), "Mirror")
        }
        TextButton(
            onClick = {
                onAspect(null)
                model.change { copy(framing = Framing()) }
            },
            enabled = framing != Framing(),
        ) { Text("Reset") }
    }
}

internal val MARK_COLOURS = listOf(
    "White" to 0xFFFFFFFF, "Black" to 0xFF000000, "Red" to 0xFFE53935, "Orange" to 0xFFFB8C00,
    "Yellow" to 0xFFFDD835, "Green" to 0xFF43A047, "Blue" to 0xFF1E88E5, "Pink" to 0xFFD81B60,
).map { (name, value) -> name to value.toInt() }

@Composable
internal fun MarkupPanel(
    tool: MarkTool,
    onTool: (MarkTool) -> Unit,
    colour: Int,
    onColour: (Int) -> Unit,
    size: Float,
    onSize: (Float) -> Unit,
    onSizeDone: () -> Unit,
    hasSelection: Boolean,
    onEditText: () -> Unit,
    onDeleteText: () -> Unit,
) = Column {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (t in MarkTool.entries) FilterChip(t == tool, { onTool(t) }, { Text(t.title) })
    }
    if (tool == MarkTool.ERASER) {
        Text("Touch a line or words to remove them.", Modifier.padding(vertical = 16.dp))
        return@Column
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        for ((name, value) in MARK_COLOURS) {
            Box(
                Modifier.size(48.dp).selectable(value == colour, role = Role.RadioButton) { onColour(value) }
                    .semantics { contentDescription = name },
                contentAlignment = Alignment.Center,
            ) {
                val ring = if (value == colour) MaterialTheme.colorScheme.primary else Color.Gray
                Box(
                    Modifier.size(if (value == colour) 36.dp else 28.dp).background(Color(value), CircleShape)
                        .border(if (value == colour) 3.dp else 1.dp, ring, CircleShape),
                )
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Size", Modifier.width(84.dp), style = MaterialTheme.typography.labelLarge)
        Slider(
            size, onSize, Modifier.weight(1f).semantics { contentDescription = "Size" },
            onValueChangeFinished = onSizeDone,
        )
    }
    if (tool == MarkTool.TEXT) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (hasSelection) {
                TextButton(onEditText) { Text("Change words") }
                TextButton(onDeleteText) { Text("Delete") }
            } else {
                Text("Tap the photo to add words. Drag words to move them.", textAlign = TextAlign.Start)
            }
        }
    }
}
