package app.darkloom.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import app.darkloom.core.Framing
import app.darkloom.core.Look

/**
 * Applies a look and a crop to a photo at full size. Works in tiles so that a very large photo
 * needs no GPU texture bigger than [tileSize]. Call it from a background thread.
 */
class PhotoRenderer(private val tileSize: Int = 2048) {

    /** Returns a new bitmap. An Ultra HDR photo's gain map is framed the same way, so it stays HDR. */
    fun render(source: Bitmap, look: Look, framing: Framing = Framing()): Bitmap {
        val colorSpace = checkNotNull(source.colorSpace) { "The photo has no colour space" }
        val (width, height) = framing.outputSize(source.width, source.height)
        val placement = framing.placement(source.width, source.height)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, colorSpace)
        val canvas = Canvas(output)
        // Smoothing is only needed when pixels land between pixels.
        val copy = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            isFilterBitmap = framing.angle != 0f
        }
        val uniforms = look.uniforms()

        LookPass().use { pass ->
            for (y in 0 until height step tileSize) {
                for (x in 0 until width step tileSize) {
                    val w = minOf(tileSize, width - x)
                    val h = minOf(tileSize, height - y)
                    val tile = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, true, colorSpace)
                    val matrix = placement.toMatrix().apply { postTranslate(-x.toFloat(), -y.toFloat()) }
                    Canvas(tile).drawBitmap(source, matrix, copy)
                    pass.load(tile)
                    pass.draw(uniforms, tile)
                    canvas.drawBitmap(tile, x.toFloat(), y.toFloat(), copy)
                    tile.recycle()
                }
            }
        }
        output.setHasAlpha(source.hasAlpha())
        source.gainmap?.let {
            output.gainmap = if (framing == Framing() && uniforms.colourKept == 1f) {
                it
            } else {
                it.redraw(source.width, source.height, width, height, placement, uniforms.colourKept)
            }
        }
        return output
    }
}

/** Turns the numbers from [Framing.placement] into the form Android draws with. */
fun FloatArray.toMatrix() = Matrix().also { it.setValues(this + floatArrayOf(0f, 0f, 1f)) }
