package app.darkloom.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Gainmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import app.darkloom.core.Glow
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

// An Ultra HDR photo is an ordinary photo plus a small "gain map" that says how much brighter each
// part gets on an HDR screen. Whatever moves in the photo has to move in its gain map too.

/** The same gain map with less colour in it, so that a grey photo does not glow in colour. */
internal fun Gainmap.redraw(colourKept: Float): Gainmap =
    redraw(1, 1, 1, 1, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f), colourKept)

/** [placement] maps the old photo's pixels to the new one's. The gain map keeps its own resolution. */
internal fun Gainmap.redraw(
    oldWidth: Int,
    oldHeight: Int,
    newWidth: Int,
    newHeight: Int,
    placement: FloatArray,
    colourKept: Float,
): Gainmap {
    val old = gainmapContents
    val turned = abs(placement[1]) > abs(placement[0])
    // How many gain map pixels there are for each photo pixel, along the new photo's sides.
    val alongX = old.width.toFloat() / oldWidth
    val alongY = old.height.toFloat() / oldHeight
    val scaleX = if (turned) alongY else alongX
    val scaleY = if (turned) alongX else alongY
    val width = (newWidth * scaleX).roundToInt().coerceAtLeast(1)
    val height = (newHeight * scaleY).roundToInt().coerceAtLeast(1)
    val matrix = Matrix().apply {
        setScale(oldWidth.toFloat() / old.width, oldHeight.toFloat() / old.height)
        postConcat(placement.toMatrix())
        postScale(width.toFloat() / newWidth, height.toFloat() / newHeight)
    }
    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        if (colourKept < 1f && old.config != Bitmap.Config.ALPHA_8) {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(colourKept) })
        }
    }
    val config = checkNotNull(old.config)
    // The same colour space as before, or Android would convert the numbers.
    val contents = old.colorSpace?.let { Bitmap.createBitmap(width, height, config, true, it) }
        ?: Bitmap.createBitmap(width, height, config)
    Canvas(contents).drawBitmap(old, matrix, paint)
    return withContents(contents)
}

/**
 * Stops anything drawn on this photo from glowing on an HDR screen. [draw] has to draw the same
 * shapes again, in photo pixels and in the one colour it is given, which means "no brighter".
 */
fun Bitmap.drawOnGainmap(draw: (canvas: Canvas, colour: Int) -> Unit) {
    val old = gainmap ?: return
    val contents = checkNotNull(old.gainmapContents.copy(checkNotNull(old.gainmapContents.config), true))
    val canvas = Canvas(contents)
    canvas.scale(contents.width.toFloat() / width, contents.height.toFloat() / height)
    draw(canvas, old.neutral())
    gainmap = old.withContents(contents)
}

/** Makes this an Ultra HDR photo whose brighter parts get up to [stops] brighter on an HDR screen. See [Glow]. */
fun Bitmap.addGlow(stops: Float) {
    if (stops <= 0f) return
    // Halving it step by step averages all pixels, so grain does not end up in the gain map.
    var small = this
    repeat(3) {
        val half = Bitmap.createScaledBitmap(small, maxOf(small.width / 2, 1), maxOf(small.height / 2, 1), true)
        if (small !== this && small !== half) small.recycle()
        small = half
    }
    val pixels = IntArray(small.width * small.height)
    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
    for (i in pixels.indices) {
        val value = (Glow.share(pixels[i]) * 255).roundToInt()
        pixels[i] = Color.rgb(value, value, value)
    }
    val contents = Bitmap.createBitmap(pixels, small.width, small.height, Bitmap.Config.ARGB_8888)
    if (small !== this) small.recycle()
    val most = 2f.pow(stops)
    gainmap = Gainmap(contents).apply {
        setRatioMin(1f, 1f, 1f)
        setRatioMax(most, most, most)
        displayRatioForFullHdr = most
    }
}

/** The gain map value for "exactly as bright as the ordinary photo". */
private fun Gainmap.neutral(): Int {
    val value = IntArray(3) { i ->
        val low = ln(ratioMin[i])
        val high = ln(ratioMax[i])
        val part = if (high == low) 0f else (-low / (high - low)).coerceIn(0f, 1f)
        (part.pow(1 / gamma[i]) * 255).roundToInt()
    }
    return if (gainmapContents.config == Bitmap.Config.ALPHA_8) {
        Color.argb(value[0], 0, 0, 0)
    } else {
        Color.rgb(value[0], value[1], value[2])
    }
}

private fun Gainmap.withContents(contents: Bitmap): Gainmap {
    val old = this
    return Gainmap(contents).apply {
        old.ratioMin.let { setRatioMin(it[0], it[1], it[2]) }
        old.ratioMax.let { setRatioMax(it[0], it[1], it[2]) }
        old.gamma.let { setGamma(it[0], it[1], it[2]) }
        old.epsilonSdr.let { setEpsilonSdr(it[0], it[1], it[2]) }
        old.epsilonHdr.let { setEpsilonHdr(it[0], it[1], it[2]) }
        displayRatioForFullHdr = old.displayRatioForFullHdr
        minDisplayRatioForHdrTransition = old.minDisplayRatioForHdrTransition
        if (Build.VERSION.SDK_INT >= 36) {
            gainmapDirection = old.gainmapDirection
            alternativeImagePrimaries = old.alternativeImagePrimaries
        }
    }
}
