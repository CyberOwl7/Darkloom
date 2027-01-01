package app.darkloom.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private const val FADED = 0.38f

/** Shrinks a little under the finger. */
@Composable
fun Modifier.pressable(interactions: InteractionSource): Modifier {
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Scrolls sideways. An edge with more behind it fades out, so that nobody misses what is there. */
@Composable
fun Modifier.scrollSideways(): Modifier {
    val state = rememberScrollState()
    // A layer of its own lets the fade remove what was drawn instead of painting over it.
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = 32.dp.toPx()
            val forward = state.canScrollForward
            val back = state.canScrollBackward
            val isRtl = layoutDirection == LayoutDirection.Rtl
            if (if (isRtl) back else forward) {
                val line = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - fade, size.width)
                drawRect(line, Offset(size.width - fade, 0f), Size(fade, size.height), blendMode = BlendMode.DstIn)
            }
            if (if (isRtl) forward else back) {
                val line = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, fade)
                drawRect(line, Offset.Zero, Size(fade, size.height), blendMode = BlendMode.DstIn)
            }
        }
        .horizontalScroll(state)
}

/** An icon in a circle. [colour] is transparent in a plain bar and [Shade] on top of a picture. */
@Composable
fun RoundButton(
    icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colour: Color = Color.Transparent,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    Box(
        modifier.size(48.dp).pressable(interactions).clip(CircleShape).background(colour)
            .clickable(interactions, null, enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else FADED),
        contentAlignment = Alignment.Center,
    ) { Icon(painterResource(icon), label, tint = tint) }
}

/** An icon with its name under it. [description] says more than the short [label], for screen readers. */
@Composable
fun ToolButton(
    icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    description: String = label,
    enabled: Boolean = true,
    isOn: Boolean = false,
    onClick: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val colour by animateColorAsState(
        if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, label = "tool",
    )
    Column(
        modifier.pressable(interactions).clip(MaterialTheme.shapes.medium)
            .clickable(interactions, null, enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                if (isOn) selected = true
            }
            .alpha(if (enabled) 1f else FADED)
            .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(painterResource(icon), null, tint = colour)
        Text(
            label, Modifier.clearAndSetSemantics { }, colour,
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** A few choices side by side, with a marker that slides to the chosen one. */
@Composable
fun PillSwitch(
    options: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colour: Color = Shade,
    /** Room on each side of a word. Less lets more choices fit beside each other in large text. */
    gap: Dp = 18.dp,
    onSelect: (Int) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val at by animateFloatAsState(
        selected.toFloat(), spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow), label = "marker",
    )
    val marker = MaterialTheme.colorScheme.primary
    Row(
        modifier.alpha(if (enabled) 1f else FADED).clip(CircleShape).background(colour).padding(4.dp)
            .width(IntrinsicSize.Max).selectableGroup()
            .drawBehind {
                val width = size.width / options.size
                val place = if (layoutDirection == LayoutDirection.Rtl) options.lastIndex - at else at
                drawRoundRect(marker, Offset(width * place, 0f), Size(width, size.height), CornerRadius(size.height / 2))
            },
    ) {
        options.forEachIndexed { i, option ->
            val words by animateColorAsState(
                if (i == selected) MaterialTheme.colorScheme.onPrimary else Color.White, label = "option",
            )
            Box(
                Modifier.weight(1f).clip(CircleShape)
                    .selectable(i == selected, enabled, Role.RadioButton) {
                        if (i != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(i)
                    }
                    .defaultMinSize(minHeight = 40.dp).padding(horizontal = gap),
                contentAlignment = Alignment.Center,
            ) { Text(option, color = words, maxLines = 1, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** One of several choices, or a switch for one thing. */
@Composable
fun Choice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val colours = MaterialTheme.colorScheme
    val back by animateColorAsState(if (selected) colours.primary else colours.surfaceContainerHighest, label = "back")
    val words = if (selected) colours.onPrimary else colours.onSurface
    // The space around the pill is part of the button, so it is easy to hit.
    Box(
        Modifier.alpha(if (enabled) 1f else FADED).clip(CircleShape)
            .selectable(selected, enabled, Role.RadioButton, onClick = onClick)
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            // The space above and below keeps rows of pills apart in large text.
            label, Modifier.padding(vertical = 4.dp).background(back, CircleShape).padding(horizontal = 16.dp, vertical = 8.dp),
            words, maxLines = 1, style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** A thin slider. The line is filled from [origin], so a setting that can go both ways starts empty in the middle. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlimSlider(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    origin: Float = range.start,
    onDone: () -> Unit = {},
) {
    val interactions = remember { MutableInteractionSource() }
    val empty = Color.White.copy(alpha = 0.2f)
    val filled = MaterialTheme.colorScheme.primary
    fun part(at: Float) = ((at - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    val state = remember(range) { SliderState(value, trackRange = range) }
    state.value = value
    Slider(
        state = state,
        onValueChange = onChange,
        modifier = modifier.semantics { contentDescription = label },
        onValueChangeFinished = onDone,
        interactionSource = interactions,
        // Room around the handle, so that it can also be held by its outer side at both ends.
        thumb = {
            Box(Modifier.padding(horizontal = 6.dp).size(22.dp).pressable(interactions).background(Color.White, CircleShape))
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                fun x(part: Float) = size.width * if (layoutDirection == LayoutDirection.Rtl) 1 - part else part
                val middle = size.height / 2
                drawLine(empty, Offset(0f, middle), Offset(size.width, middle), size.height, StrokeCap.Round)
                drawLine(filled, Offset(x(part(origin)), middle), Offset(x(part(value)), middle), size.height, StrokeCap.Round)
            }
        },
    )
}

/** One setting: its name, a slider and its number. With [onReset], tapping the number puts the setting back to [neutral]. */
@Composable
fun SliderRow(
    title: String,
    value: Float,
    onChange: (Float) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = -1f..1f,
    neutral: Float = 0f,
    show: (Float) -> String = { "${(it * 100).roundToInt()}" },
    onReset: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Grows with the text size, so that no title is broken in the middle of a word.
        val fontScale = LocalDensity.current.fontScale
        Text(title, Modifier.width(84.dp * fontScale), style = MaterialTheme.typography.labelLarge)
        SlimSlider(
            title, value, onChange,
            // The gap keeps a finger on the far end of the slider off the reset button.
            Modifier.weight(1f).padding(end = 8.dp),
            range, origin = if (range.start < 0) neutral else range.start, onDone = onDone,
        )
        // Wider for large text, so that the end of the number is not cut off.
        val numberWidth = Modifier.width(maxOf(72.dp, 48.dp * fontScale))
        val style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
        if (onReset == null) {
            Text(show(value), numberWidth, textAlign = TextAlign.Center, maxLines = 1, style = style)
        } else {
            TextButton(
                onClick = onReset,
                enabled = value != neutral,
                modifier = numberWidth.semantics { contentDescription = "Reset $title" },
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) { Text(show(value), maxLines = 1, style = style) }
        }
    }
}

/** A filter or a saved look, shown on a small [picture]. */
@Composable
fun LookSample(name: String, picture: ImageBitmap?, isSelected: Boolean, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        Modifier.width(72.dp).selectable(isSelected, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(72.dp).border(2.dp, if (isSelected) accent else Color.Transparent, MaterialTheme.shapes.medium)
                .padding(4.dp).clip(MaterialTheme.shapes.small).background(Color.DarkGray),
        ) { if (picture != null) Image(picture, null, Modifier.size(72.dp), contentScale = ContentScale.Crop) }
        Text(
            name, Modifier.padding(top = 4.dp), if (isSelected) accent else MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** Colours to choose from, each with its name for screen readers. */
@Composable
fun ColourDots(colours: List<Pair<String, Int>>, selected: Int, onPick: (Int) -> Unit) {
    Row {
        for ((name, value) in colours) {
            val isOn = value == selected
            Box(
                Modifier.size(48.dp).clip(CircleShape).selectable(isOn, role = Role.RadioButton) { onPick(value) }
                    .semantics { contentDescription = name },
                contentAlignment = Alignment.Center,
            ) {
                val ring = if (isOn) MaterialTheme.colorScheme.primary else Color.Gray
                Box(
                    Modifier.size(if (isOn) 36.dp else 28.dp).background(Color(value), CircleShape)
                        .border(if (isOn) 3.dp else 1.dp, ring, CircleShape),
                )
            }
        }
    }
}

/** What an empty screen says. [action] can offer a way on. */
@Composable
fun EmptyState(icon: Int, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.padding(40.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(88.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(painterResource(icon), null, Modifier.size(36.dp), MaterialTheme.colorScheme.primary) }
        Text(
            text, color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
        )
        action()
    }
}
