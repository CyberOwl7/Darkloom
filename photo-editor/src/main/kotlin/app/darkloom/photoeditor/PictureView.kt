package app.darkloom.photoeditor

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Outline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import app.darkloom.core.Framing
import app.darkloom.engine.toMatrix
import kotlin.math.abs
import kotlin.math.hypot

/** Where the framed photo sits on the screen: a box in the middle, and how the photo maps into it. */
internal class Fitted(photo: Bitmap, framing: Framing, screen: Size) {
    private val size = framing.outputSize(photo.width, photo.height)
    private val scale = minOf(screen.width / size.first, screen.height / size.second)
    val box = Size(size.first * scale, size.second * scale).let {
        Rect(Offset((screen.width - it.width) / 2, (screen.height - it.height) / 2), it)
    }
    val matrix = framing.placement(photo.width, photo.height, scale)
    val placement = Placement(matrix, photo.width, photo.height)

    /** How much of the photo's longer side is in view, so that new marks look the same on any crop. */
    val visiblePart = maxOf(size.first, size.second).toFloat() / maxOf(photo.width, photo.height)
}

internal fun DrawScope.drawPhoto(fitted: Fitted, photo: Bitmap, marks: List<Mark>) {
    val box = fitted.box
    clipRect(box.left, box.top, box.right, box.bottom) {
        translate(box.left, box.top) {
            drawIntoCanvas {
                it.nativeCanvas.drawBitmap(photo, fitted.matrix.toMatrix(), Paint(Paint.FILTER_BITMAP_FLAG))
                MarkPainter.draw(it.nativeCanvas, marks, fitted.placement)
            }
        }
    }
}

/** The finished photo. Holding a finger on it shows the photo without the look and the marks. */
@Composable
internal fun PictureView(model: EditorModel, modifier: Modifier = Modifier) {
    var comparing by remember { mutableStateOf(false) }
    Canvas(
        modifier
            .semantics { contentDescription = "Photo. Hold to compare with the original." }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    comparing = true
                    waitForUpOrCancellation()
                    comparing = false
                }
            },
    ) {
        val original = model.original ?: return@Canvas
        val photo = if (comparing) original else model.preview ?: original
        drawPhoto(Fitted(photo, model.edit.framing, size), photo, if (comparing) emptyList() else model.edit.marks)
    }
}

/** The whole photo with a box to drag. [aspect] is the box's width divided by its height, or null for any shape. */
@Composable
internal fun CropView(model: EditorModel, aspect: Float?, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .semantics { contentDescription = "Photo with a crop box" }
            .pointerInput(aspect) { dragCropBox(model, aspect) },
    ) {
        val photo = model.preview ?: model.original ?: return@Canvas
        val framing = model.edit.framing
        val fitted = Fitted(photo, framing.uncropped(), size.inset(HANDLE.toPx()))
        translate(HANDLE.toPx(), HANDLE.toPx()) {
            drawPhoto(fitted, photo, model.edit.marks)
            val crop = framing.boxIn(fitted.box)
            for (outside in listOf(
                fitted.box.copy(bottom = crop.top),
                fitted.box.copy(top = crop.bottom),
                Rect(fitted.box.left, crop.top, crop.left, crop.bottom),
                Rect(crop.right, crop.top, fitted.box.right, crop.bottom),
            )) drawRect(Color.Black.copy(alpha = 0.6f), outside.topLeft, outside.size)

            val thin = 1.dp.toPx()
            for (i in 1..2) {
                val x = crop.left + crop.width * i / 3
                val y = crop.top + crop.height * i / 3
                drawLine(Color.White.copy(alpha = 0.5f), Offset(x, crop.top), Offset(x, crop.bottom), thin)
                drawLine(Color.White.copy(alpha = 0.5f), Offset(crop.left, y), Offset(crop.right, y), thin)
            }
            drawRect(Color.White, crop.topLeft, crop.size, style = Outline(2 * thin))
            for ((x, y) in handles(aspect)) drawCircle(Color.White, 6.dp.toPx(), crop.handle(x, y))
        }
    }
}

private val HANDLE = 24.dp

private fun Size.inset(by: Float) = Size(maxOf(1f, width - 2 * by), maxOf(1f, height - 2 * by))

private fun Framing.boxIn(frame: Rect) = Rect(
    frame.left + left * frame.width,
    frame.top + top * frame.height,
    frame.left + right * frame.width,
    frame.top + bottom * frame.height,
)

private fun Rect.handle(x: Int, y: Int) = Offset(center.x + x * width / 2, center.y + y * height / 2)

/** The corners, and the middle of each side unless the shape is locked. */
private fun handles(aspect: Float?): List<Pair<Int, Int>> = buildList {
    for (x in -1..1) for (y in -1..1) {
        if (abs(x) + abs(y) == 2 || (aspect == null && abs(x) + abs(y) == 1)) add(x to y)
    }
}

private suspend fun PointerInputScope.dragCropBox(model: EditorModel, aspect: Float?) = awaitEachGesture {
    val down = awaitFirstDown()
    val photo = model.original ?: return@awaitEachGesture
    val start = model.edit.framing
    val fitted = Fitted(photo, start.uncropped(), size.toSize().inset(HANDLE.toPx()))
    val touch = down.position - Offset(HANDLE.toPx(), HANDLE.toPx())
    val box = start.boxIn(fitted.box)
    val handle = handles(aspect).minBy { (x, y) -> (box.handle(x, y) - touch).getDistance() }
        .takeIf { (x, y) -> (box.handle(x, y) - touch).getDistance() < 2 * HANDLE.toPx() }
    if (handle == null && !box.contains(touch)) return@awaitEachGesture
    val relative = aspect?.let { it / start.frameAspect(photo.width, photo.height) }

    // Measured from where the drag began, so pulling past an edge and back does not shift the box.
    trackDrag(down.position) { at ->
        val dx = (at.x - down.position.x) / fitted.box.width
        val dy = (at.y - down.position.y) / fitted.box.height
        val moved = if (handle == null) {
            start.moveCrop(dx, dy)
        } else {
            start.dragCrop(handle.first, handle.second, dx, dy, relative)
        }
        model.drag { copy(framing = moved) }
    }
    model.settle()
}

/** What a finger does on the photo in the markup tool. */
internal enum class MarkTool(val title: String) { PEN("Pen"), HIGHLIGHTER("Highlighter"), TEXT("Text"), ERASER("Eraser") }

/** The finished photo, to draw on. [selected] is the place in the list of the words being changed. */
@Composable
internal fun MarkupView(
    model: EditorModel,
    tool: MarkTool,
    colour: Int,
    size: Float,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    onAddText: (x: Float, y: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier
            .semantics { contentDescription = "Photo to draw on" }
            .pointerInput(tool, colour, size) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val photo = model.original ?: return@awaitEachGesture
                    val fitted = Fitted(photo, model.edit.framing, this@pointerInput.size.toSize())
                    val touch = down.position - fitted.box.topLeft
                    val slack = 12.dp.toPx()
                    when (tool) {
                        MarkTool.PEN, MarkTool.HIGHLIGHTER -> {
                            if (!fitted.box.contains(down.position)) return@awaitEachGesture
                            drawStroke(
                                model, fitted, down.position, 2.dp.toPx(),
                                Stroke(colour, size * fitted.visiblePart, emptyList(), tool == MarkTool.HIGHLIGHTER),
                            )
                        }
                        MarkTool.ERASER -> {
                            erase(model, fitted, touch, slack)
                            trackDrag(down.position) { erase(model, fitted, it - fitted.box.topLeft, slack) }
                            onSelect(null)
                            model.settle()
                        }
                        MarkTool.TEXT -> {
                            val index = model.edit.marks.indexOfLast {
                                it is Label && MarkPainter.isOn(it, fitted.placement, touch.x, touch.y, slack)
                            }
                            if (index < 0) {
                                val up = waitForUpOrCancellation()
                                if (up != null && fitted.box.contains(up.position)) {
                                    onAddText(
                                        fitted.placement.photoX(touch.x, touch.y),
                                        fitted.placement.photoY(touch.x, touch.y),
                                    )
                                }
                            } else {
                                onSelect(index)
                                moveLabel(model, fitted, index, down.position)
                            }
                        }
                    }
                }
            },
    ) {
        val photo = model.preview ?: model.original ?: return@Canvas
        val fitted = Fitted(photo, model.edit.framing, this.size)
        drawPhoto(fitted, photo, model.edit.marks)
        val label = selected?.let(model.edit.marks::getOrNull) as? Label
        if (tool == MarkTool.TEXT && label != null) {
            val at = Offset(fitted.placement.x(label.x, label.y), fitted.placement.y(label.x, label.y)) + fitted.box.topLeft
            val reach = label.size * fitted.placement.unit
            drawLine(
                Color.White, at + Offset(-reach, reach), at + Offset(reach, reach), 2.dp.toPx(),
            )
        }
    }
}

private suspend fun AwaitPointerEventScope.drawStroke(
    model: EditorModel,
    fitted: Fitted,
    start: Offset,
    smallestStep: Float,
    stroke: Stroke,
) {
    val before = model.edit
    val points = ArrayList<Float>()
    var last = start
    fun add(at: Offset) {
        val x = at.x - fitted.box.left
        val y = at.y - fitted.box.top
        points += fitted.placement.photoX(x, y)
        points += fitted.placement.photoY(x, y)
        last = at
        model.drag { before.copy(marks = before.marks + stroke.copy(points = points.toList())) }
    }
    add(start)
    trackDrag(start) { if (hypot(it.x - last.x, it.y - last.y) >= smallestStep) add(it) }
    model.settle()
}

private suspend fun AwaitPointerEventScope.moveLabel(
    model: EditorModel,
    fitted: Fitted,
    index: Int,
    start: Offset,
) {
    val label = model.edit.marks[index] as Label
    val place = fitted.placement
    val x = place.x(label.x, label.y)
    val y = place.y(label.x, label.y)
    trackDrag(start) { at ->
        // Kept on the visible photo, or the words could not be reached again.
        val toX = (x + at.x - start.x).coerceIn(0f, fitted.box.width)
        val toY = (y + at.y - start.y).coerceIn(0f, fitted.box.height)
        val moved = label.copy(x = place.photoX(toX, toY), y = place.photoY(toX, toY))
        model.drag { copy(marks = marks.toMutableList().apply { set(index, moved) }) }
    }
    model.settle()
}

private fun erase(model: EditorModel, fitted: Fitted, at: Offset, slack: Float) {
    val place = fitted.placement
    val kept = model.edit.marks.filterNot {
        when (it) {
            is Stroke -> place.distance(it, at.x, at.y) <= it.size * place.unit / 2 + slack
            is Label -> MarkPainter.isOn(it, place, at.x, at.y, 0f)
        }
    }
    if (kept.size < model.edit.marks.size) model.drag { copy(marks = kept) }
}

/** Follows one finger until it lifts. */
internal suspend fun AwaitPointerEventScope.trackDrag(
    start: Offset,
    onMove: (Offset) -> Unit,
) {
    var last = start
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull() ?: return
        if (change.position != last) {
            last = change.position
            onMove(last)
            change.consume()
        }
        if (!change.pressed) return
    }
}
