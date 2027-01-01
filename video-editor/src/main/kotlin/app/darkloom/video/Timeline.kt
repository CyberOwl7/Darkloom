package app.darkloom.video

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private val CLIP_TOP = 8.dp
private val CLIP_HEIGHT = 56.dp
private val CAPTION_TOP = 72.dp
private val CAPTION_HEIGHT = 28.dp
private val CAPTION_STEP = 32.dp
private const val MOST_ROWS = 3
private val REACH = 22.dp
private val ROUND = 8.dp

/** Clips with their captions below. Drag to move through the video, tap to select, drag an end to trim, pinch to zoom. */
@Composable
internal fun Timeline(model: VideoEditorModel, edit: VideoEdit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    var pixelsPerMs by remember { mutableFloatStateOf(0.06f * density) }
    val newest by rememberUpdatedState(edit)
    val accent = MaterialTheme.colorScheme.primary
    val captionColour = MaterialTheme.colorScheme.secondaryContainer
    val captionText = TextStyle(MaterialTheme.colorScheme.onSecondaryContainer, 12.sp)
    val measurer = rememberTextMeasurer()

    // Fractions of a millisecond add up in a slow drag, so they are kept here.
    val exact = remember { mutableFloatStateOf(0f) }
    val scroll = rememberScrollableState { delta ->
        val wanted = -delta / pixelsPerMs + exact.floatValue
        val whole = wanted.toLong()
        val target = model.positionMs + whole
        exact.floatValue = wanted - whole
        model.seek(target)
        // Stops a fling at either end.
        if (target in 0..newest.durationMs) delta else 0f
    }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress }.collect { if (it) model.startScrubbing() else model.stopScrubbing() }
    }

    val rows = edit.captionRows()
    // One row is always there, so the screen does not jump when the first caption is added.
    val shownRows = ((rows.values.maxOrNull() ?: 0) + 1).coerceAtMost(MOST_ROWS)

    Canvas(
        modifier.fillMaxWidth().height(CAPTION_TOP + CAPTION_STEP * shownRows + 4.dp)
            // Clips that have passed the playhead would otherwise be drawn over the video beside this.
            .clipToBounds()
            .semantics {
                contentDescription = "Timeline"
                stateDescription = "${clock(model.positionMs)} of ${clock(edit.durationMs)}"
                progressBarRangeInfo = ProgressBarRangeInfo(model.positionMs.toFloat(), 0f..edit.durationMs.toFloat())
                setProgress {
                    model.pause()
                    model.seek(it.roundToLong())
                    true
                }
            }
            .scrollable(scroll, Orientation.Horizontal)
            // Inside the scrolling, so that it sees each touch first and can keep it.
            .pointerInput(model) {
                timelineGestures(model, { newest }, { pixelsPerMs }) {
                    pixelsPerMs = (pixelsPerMs * it).coerceIn(0.004f * density, 0.4f * density)
                }
            },
    ) {
        val scale = TimelineScale(model.positionMs, size.width / 2, pixelsPerMs)
        var start = 0L
        for (clip in edit.clips) {
            drawClip(clip, start, scale, model.thumbnails)
            start += clip.durationMs
        }
        // After all clips, so that the next one does not cover a handle.
        edit.clip(model.selected ?: 0)?.let {
            val (corner, area) = clipPlace(it, edit.startOf(it.id), scale)
            drawHandles(corner, area, accent)
        }
        for (caption in edit.captions) {
            val row = rows[caption.id]?.takeIf { it < MOST_ROWS } ?: continue
            val left = scale.x(caption.startMs)
            val width = scale.x(caption.endMs) - left
            if (left > size.width || left + width < 0) continue
            val corner = Offset(left, (CAPTION_TOP + CAPTION_STEP * row).toPx())
            val area = Size(width, CAPTION_HEIGHT.toPx())
            drawRoundRect(captionColour, corner, area, CornerRadius(ROUND.toPx()))
            if (width > 24.dp.toPx()) {
                val line = measurer.measure(
                    caption.text.replace('\n', ' '), captionText, TextOverflow.Ellipsis, maxLines = 1,
                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = (width - 12.dp.toPx()).toInt()),
                )
                drawText(line, topLeft = corner + Offset(6.dp.toPx(), (area.height - line.size.height) / 2))
            }
            if (caption.id == model.selected) drawHandles(corner, area, accent)
        }
        drawLine(
            Color.White, Offset(size.width / 2, 2.dp.toPx()), Offset(size.width / 2, size.height - 2.dp.toPx()),
            3.dp.toPx(), StrokeCap.Round,
        )
    }
}

private fun DrawScope.clipPlace(clip: Clip, startMs: Long, scale: TimelineScale): Pair<Offset, Size> {
    val left = scale.x(startMs)
    // A thin gap shows where one clip ends and the next begins.
    val width = (scale.x(startMs + clip.durationMs) - left - 2.dp.toPx()).coerceAtLeast(1f)
    return Offset(left, CLIP_TOP.toPx()) to Size(width, CLIP_HEIGHT.toPx())
}

private fun DrawScope.drawClip(clip: Clip, startMs: Long, scale: TimelineScale, thumbnails: Thumbnails) {
    val (corner, area) = clipPlace(clip, startMs, scale)
    val left = corner.x
    val width = area.width
    if (left > size.width || left + width < 0) return
    val shape = Path().apply { addRoundRect(RoundRect(Rect(corner, area), CornerRadius(ROUND.toPx()))) }
    clipPath(shape) {
        drawRect(Color.DarkGray, corner, area)
        // Tiles stand at fixed places in the file, so trimming uncovers them instead of sliding them.
        val tile = area.height
        val pixelsPerSourceMs = scale.pixelsPerMs / clip.speed
        val fileLeft = left - clip.startMs * pixelsPerSourceMs
        val first = ((maxOf(left, 0f) - fileLeft) / tile).toInt()
        val last = ((minOf(left + width, size.width) - fileLeft) / tile).toInt()
        for (i in first..last) {
            // Whole seconds, so that zooming does not ask for a new set of pictures at every step.
            val time = (i * tile / pixelsPerSourceMs / 1000).toLong() * 1000
            val picture = thumbnails.at(clip.uri, time.coerceAtMost(clip.sourceMs)) ?: continue
            val side = minOf(picture.width, picture.height)
            drawImage(
                picture,
                srcOffset = IntOffset((picture.width - side) / 2, (picture.height - side) / 2),
                srcSize = IntSize(side, side),
                dstOffset = IntOffset((fileLeft + i * tile).roundToInt(), corner.y.roundToInt()),
                dstSize = IntSize(tile.roundToInt() + 1, tile.roundToInt() + 1),
            )
        }
    }
}

/** A frame with a grip at each end, to drag. */
private fun DrawScope.drawHandles(corner: Offset, area: Size, colour: Color) {
    val grip = 12.dp.toPx()
    val line = 3.dp.toPx()
    val inside = Rect(corner, area)
    val frame = Path().apply {
        fillType = PathFillType.EvenOdd
        val outside = Rect(inside.left - grip, inside.top - line, inside.right + grip, inside.bottom + line)
        addRoundRect(RoundRect(outside, CornerRadius(ROUND.toPx())))
        addRoundRect(RoundRect(inside, CornerRadius(4.dp.toPx())))
    }
    drawPath(frame, colour)
    for (x in listOf(inside.left - grip / 2, inside.right + grip / 2)) {
        val reach = 7.dp.toPx()
        drawLine(
            Color.Black.copy(alpha = 0.6f), Offset(x, inside.center.y - reach), Offset(x, inside.center.y + reach),
            2.dp.toPx(), StrokeCap.Round,
        )
    }
}

private suspend fun PointerInputScope.timelineGestures(
    model: VideoEditorModel,
    edit: () -> VideoEdit,
    pixelsPerMs: () -> Float,
    onZoom: (Float) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    val base = edit()
    val basePosition = model.positionMs
    val scale = TimelineScale(basePosition, size.width / 2f, pixelsPerMs())
    val row = if (down.position.y < CAPTION_TOP.toPx()) null else ((down.position.y - CAPTION_TOP.toPx()) / CAPTION_STEP.toPx()).toInt()
    val grip = base.gripAt(row, down.position.x, scale, model.selected, REACH.toPx())
    // A clip's body scrolls the timeline. Its ends, and the selected caption, are dragged.
    val draggable = grip != null && grip.id == model.selected && (row != null || grip !is Grip.Body)
    if (draggable) {
        val dragged = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
        if (dragged != null) {
            // Every step starts from the edit before the drag, so going back and forth loses nothing.
            horizontalDrag(dragged.id) {
                it.consume()
                model.drag(base, basePosition, grip, ((it.position.x - down.position.x) / scale.pixelsPerMs).roundToLong())
            }
            model.endGesture()
            return@awaitEachGesture
        }
    }
    var moved = false
    do {
        val event = awaitPointerEvent()
        if (event.changes.count { it.pressed } > 1) {
            moved = true
            onZoom(event.calculateZoom())
            event.changes.forEach { if (it.positionChanged()) it.consume() }
        }
        if (event.changes.any { it.isConsumed || (it.position - down.position).getDistance() > viewConfiguration.touchSlop }) {
            moved = true
        }
    } while (event.changes.any { it.pressed })
    if (!moved) model.selected = grip?.id?.takeIf { it != model.selected }
}

/** Applies a drag of [byMs] on the timeline to the edit [base] from before the drag. */
private fun VideoEditorModel.drag(base: VideoEdit, basePosition: Long, grip: Grip, byMs: Long) {
    val clip = base.clip(grip.id)
    if (clip == null) {
        val new = base.changeCaption(grip.id) {
            when (grip) {
                is Grip.Start -> it.copy(startMs = (it.startMs + byMs).coerceIn(0, it.endMs - Clip.MIN_MS))
                is Grip.End -> it.copy(endMs = it.endMs + byMs)
                is Grip.Body -> {
                    val by = byMs.coerceIn(-it.startMs, base.durationMs - it.endMs)
                    it.copy(startMs = it.startMs + by, endMs = it.endMs + by)
                }
            }
        }
        change(new, gesture = grip)
        return
    }
    val bySource = (byMs * clip.speed.toDouble()).roundToLong()
    if (grip is Grip.Start) {
        val new = base.trimStart(clip.id, clip.startMs + bySource)
        // Keeps the clip's other end still on the screen, so the dragged end follows the finger.
        val shorter = clip.durationMs - checkNotNull(new.clip(clip.id)).durationMs
        trimTo(new, clip.id, atStart = true, timelineMs = basePosition - shorter)
    } else {
        trimTo(base.trimEnd(clip.id, clip.endMs + bySource), clip.id, atStart = false, timelineMs = basePosition)
    }
}

/** Such as 1:05.3 */
internal fun clock(timeMs: Long): String {
    val tenths = timeMs.coerceAtLeast(0) / 100
    return "%d:%02d.%d".format(tenths / 600, tenths / 10 % 60, tenths % 10)
}
