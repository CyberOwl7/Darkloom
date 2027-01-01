package app.darkloom.photoeditor

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import app.darkloom.design.SlimSlider
import app.darkloom.engine.toMatrix
import kotlin.math.hypot

/** The remove tool. What the user covers waits here until they tap Remove, because each removal takes a while. */
internal class RemoveState(private val model: EditorModel) {
    private var covered by mutableStateOf(emptyList<Stroke>())

    /** All that the finished lines take out, with the insides of rings. Shown in place of those lines. */
    private var cover by mutableStateOf<Cover?>(null)
    private var slider by mutableFloatStateOf(0.35f)

    private class Cover(val lines: Int, val picture: Bitmap, val place: RectF)

    @Composable
    fun View(modifier: Modifier) = Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.fillMaxSize()
                .semantics { contentDescription = "Photo. Cover what you want to remove." }
                .pointerInput(model) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val photo = model.original ?: return@awaitEachGesture
                        val fitted = Fitted(photo, model.edit.framing, size.toSize())
                        if (model.isRemoving || !fitted.box.contains(down.position)) return@awaitEachGesture
                        val before = covered
                        val width = (0.01f + 0.14f * slider * slider) * fitted.visiblePart
                        val points = ArrayList<Float>()
                        var last = down.position
                        fun add(at: Offset) {
                            val x = at.x - fitted.box.left
                            val y = at.y - fitted.box.top
                            points += fitted.placement.photoX(x, y)
                            points += fitted.placement.photoY(x, y)
                            last = at
                            covered = before + Stroke(COVER, width, points.toList(), isHighlighter = true)
                        }
                        add(last)
                        trackDrag(last) { if (hypot(it.x - last.x, it.y - last.y) >= 2.dp.toPx()) add(it) }
                        cover = cover(photo)
                    }
                },
        ) {
            val photo = model.preview ?: model.original ?: return@Canvas
            val fitted = Fitted(photo, model.edit.framing, size)
            drawPhoto(fitted, photo, model.edit.marks)
            val box = fitted.box
            clipRect(box.left, box.top, box.right, box.bottom) {
                translate(box.left, box.top) {
                    drawIntoCanvas {
                        MarkPainter.draw(it.nativeCanvas, covered.drop(cover?.lines ?: 0), fitted.placement)
                        cover?.let { cover ->
                            it.nativeCanvas.concat(fitted.matrix.toMatrix())
                            it.nativeCanvas.drawBitmap(cover.picture, null, cover.place, Paint(Paint.FILTER_BITMAP_FLAG))
                        }
                    }
                }
            }
        }
        if (model.isRemoving) CircularProgressIndicator()
    }

    @Composable
    fun Panel() = Column {
        Text("Cover something with your finger, or draw a ring close around it. Include its shadow, then tap Remove.", Modifier.padding(horizontal = SIDE, vertical = 8.dp))
        Row(Modifier.padding(horizontal = SIDE), verticalAlignment = Alignment.CenterVertically) {
            Text("Size", Modifier.width(84.dp), style = MaterialTheme.typography.labelLarge)
            SlimSlider("Size", slider, { slider = it }, Modifier.weight(1f))
        }
        Row(Modifier.padding(horizontal = SIDE), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    val removal = Removal(covered.map { Stroke(0, it.size, it.points) })
                    clear()
                    model.change { copy(removals = removals + removal) }
                },
                enabled = covered.isNotEmpty() && !model.isRemoving,
            ) { Text("Remove") }
            TextButton(::clear, enabled = covered.isNotEmpty()) { Text("Clear") }
        }
    }

    private fun cover(photo: Bitmap): Cover? {
        val removal = Removal(covered)
        val part = Surroundings.of(removal, photo.width, photo.height) ?: return null
        val cover = ObjectRemover.cover(removal, part, photo.width, photo.height)
        val colours = IntArray(cover.size) { ((cover[it] * MarkPainter.HIGHLIGHTER_ALPHA).toInt() shl 24) or (COVER and 0xFFFFFF) }
        return Cover(
            covered.size, Bitmap.createBitmap(colours, Eraser.SIDE, Eraser.SIDE, Bitmap.Config.ARGB_8888),
            RectF(part.left.toFloat(), part.top.toFloat(), (part.left + part.width).toFloat(), (part.top + part.height).toFloat()),
        )
    }

    private fun clear() {
        covered = emptyList()
        cover = null
    }

    private companion object {
        const val COVER = 0xFFFF1744.toInt()
    }
}
