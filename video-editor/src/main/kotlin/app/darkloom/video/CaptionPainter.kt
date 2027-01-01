package app.darkloom.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.OptIn
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws captions and stickers for the preview and the export alike. Everything is sized from the frame, so a
 * small preview and a 4K export match.
 */
internal object CaptionPainter {

    fun draw(canvas: Canvas, captions: List<Caption>, width: Int, height: Int) {
        for (caption in captions) {
            val block = Block(caption, width, height)
            canvas.save()
            canvas.translate(caption.x * width, caption.y * height)
            canvas.rotate(caption.degrees)
            if (caption.box) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(160, 0, 0, 0) }
                canvas.drawRoundRect(
                    -block.halfWidth, -block.halfHeight, block.halfWidth, block.halfHeight,
                    block.padding, block.padding, paint,
                )
            }
            canvas.translate(-block.layout.width / 2f, -block.layout.height / 2f)
            block.layout.draw(canvas)
            canvas.restore()
        }
    }

    /** The topmost caption under a point of the frame. [slop] widens small captions so a finger can hit them. */
    fun hit(captions: List<Caption>, x: Float, y: Float, width: Int, height: Int, slop: Float): Caption? =
        captions.lastOrNull {
            val block = Block(it, width, height)
            // Turns the point back by the caption's own angle.
            val angle = Math.toRadians(-it.degrees.toDouble())
            val dx = x - it.x * width
            val dy = y - it.y * height
            abs(dx * cos(angle) - dy * sin(angle)) <= block.halfWidth + slop &&
                abs(dx * sin(angle) + dy * cos(angle)) <= block.halfHeight + slop
        }

    /** Half the caption's width and height in a frame of this size, before it is turned. */
    fun halfSize(caption: Caption, width: Int, height: Int): Pair<Float, Float> =
        Block(caption, width, height).let { it.halfWidth to it.halfHeight }

    private class Block(caption: Caption, width: Int, height: Int) {
        private val letter = caption.size * minOf(width, height)
        val padding = letter * 0.25f
        val layout: StaticLayout
        val halfWidth: Float
        val halfHeight: Float

        init {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = caption.colour
                textSize = letter
                typeface = Typeface.DEFAULT_BOLD
                // Keeps the shapes the same at every size, so lines break in the same places.
                isLinearText = true
                isSubpixelText = true
                if (!caption.box && !caption.sticker) setShadowLayer(letter * 0.08f, 0f, letter * 0.03f, Color.argb(200, 0, 0, 0))
            }
            val widest = (width * 0.92f).toInt().coerceAtLeast(1)
            val wanted = ceil(Layout.getDesiredWidth(caption.text, paint)).toInt() + 1
            layout = StaticLayout.Builder
                .obtain(caption.text, 0, caption.text.length, paint, wanted.coerceIn(1, widest))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            halfWidth = layout.width / 2f + padding
            halfHeight = layout.height / 2f + padding * 0.5f
        }
    }
}

/** Puts [CaptionPainter]'s drawing on each exported frame. */
@OptIn(UnstableApi::class)
internal class CaptionOverlay(private val edit: VideoEdit) : BitmapOverlay() {
    private lateinit var picture: Bitmap
    private var drawn: List<Caption> = emptyList()

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        picture = Bitmap.createBitmap(videoSize.width, videoSize.height, Bitmap.Config.ARGB_8888)
        drawn = emptyList()
    }

    /** Media3 uploads the picture again only after it was drawn on, so frames without a change cost little. */
    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val showing = edit.captionsAt(presentationTimeUs / 1000)
        if (showing != drawn) {
            picture.eraseColor(Color.TRANSPARENT)
            CaptionPainter.draw(Canvas(picture), showing, picture.width, picture.height)
            drawn = showing
        }
        return picture
    }
}
