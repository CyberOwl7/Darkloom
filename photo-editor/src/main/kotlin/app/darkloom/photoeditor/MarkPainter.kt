package app.darkloom.photoeditor

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Draws marks the same way on screen and in the saved photo. */
internal object MarkPainter {
    private const val HIGHLIGHTER_ALPHA = 0x66

    /** Draws in each mark's own colour, or solid marks only in [oneColour] to cover a gain map. */
    fun draw(canvas: Canvas, marks: List<Mark>, placement: Placement, oneColour: Int? = null) {
        for (mark in marks) {
            when (mark) {
                is Stroke -> if (oneColour == null || !mark.isHighlighter) draw(canvas, mark, placement, oneColour)
                is Label -> draw(canvas, mark, placement, oneColour)
            }
        }
    }

    private fun draw(canvas: Canvas, stroke: Stroke, place: Placement, oneColour: Int?) {
        val p = stroke.points
        if (p.size < 2) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = oneColour ?: stroke.colour
            if (stroke.isHighlighter) alpha = HIGHLIGHTER_ALPHA
            style = Paint.Style.STROKE
            strokeWidth = stroke.size * place.unit
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        var x = place.x(p[0], p[1])
        var y = place.y(p[0], p[1])
        if (p.size == 2) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(x, y, paint.strokeWidth / 2, paint)
            return
        }
        // Curves through the middle of each piece, with the finger's own points pulling them into shape.
        val path = Path().apply { moveTo(x, y) }
        for (i in 2 until p.size - 1 step 2) {
            val nextX = place.x(p[i], p[i + 1])
            val nextY = place.y(p[i], p[i + 1])
            path.quadTo(x, y, (x + nextX) / 2, (y + nextY) / 2)
            x = nextX
            y = nextY
        }
        path.lineTo(x, y)
        canvas.drawPath(path, paint)
    }

    private fun draw(canvas: Canvas, label: Label, place: Placement, oneColour: Int?) {
        val paint = paint(label, place).apply { color = oneColour ?: label.colour }
        val lines = label.text.lines()
        val metrics = paint.fontMetrics
        val lineHeight = metrics.descent - metrics.ascent
        val x = place.x(label.x, label.y)
        val y = place.y(label.x, label.y)
        canvas.save()
        canvas.rotate(place.canvasAngle(label.angle), x, y)
        lines.forEachIndexed { i, line ->
            canvas.drawText(line, x, y - lineHeight * lines.size / 2 - metrics.ascent + lineHeight * i, paint)
        }
        canvas.restore()
    }

    private fun paint(label: Label, place: Placement) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = label.size * place.unit
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    /** Whether a tap at [x], [y] on the canvas lands on the words, give or take [slack] pixels. */
    fun isOn(label: Label, place: Placement, x: Float, y: Float, slack: Float): Boolean {
        val paint = paint(label, place)
        val lines = label.text.lines()
        val halfWidth = lines.maxOf(paint::measureText) / 2 + slack
        val halfHeight = (paint.fontMetrics.descent - paint.fontMetrics.ascent) * lines.size / 2 + slack
        val radians = Math.toRadians(-place.canvasAngle(label.angle).toDouble())
        val dx = x - place.x(label.x, label.y)
        val dy = y - place.y(label.x, label.y)
        val along = dx * cos(radians) - dy * sin(radians)
        val across = dx * sin(radians) + dy * cos(radians)
        return abs(along) <= halfWidth && abs(across) <= halfHeight
    }
}
