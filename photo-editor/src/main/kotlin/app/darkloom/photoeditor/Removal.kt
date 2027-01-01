package app.darkloom.photoeditor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import app.darkloom.core.RawSettings
import app.darkloom.engine.fillGainmap
import kotlinx.serialization.Serializable

/** Paints over things in a picture. `app` supplies it, because the model lives in its own module. */
fun interface Eraser {
    /** [picture] is [SIDE] by [SIDE] pixels. Returns it with everything in [hole] made up from what is around it. */
    fun fill(picture: IntArray, hole: BooleanArray): IntArray

    companion object {
        const val SIDE = 512
    }
}

/** Something to take out of the photo, covered with the finger. Only the places and sizes of the lines count. */
@Serializable
data class Removal(val strokes: List<Stroke>)

/** The part of a photo the model gets to see: what is covered and about as much again around it. */
internal data class Surroundings(val left: Int, val top: Int, val width: Int, val height: Int) {
    companion object {
        /** Null if nothing on the photo is covered. */
        fun of(removal: Removal, width: Int, height: Int): Surroundings? {
            val unit = maxOf(width, height)
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (stroke in removal.strokes) for (i in 0 until stroke.points.size - 1 step 2) {
                val x = stroke.points[i] * width
                val y = stroke.points[i + 1] * height
                val reach = stroke.size * unit / 2
                left = minOf(left, x - reach)
                right = maxOf(right, x + reach)
                top = minOf(top, y - reach)
                bottom = maxOf(bottom, y + reach)
            }
            if (right <= 0 || bottom <= 0 || left >= width || top >= height) return null
            val side = maxOf(2 * maxOf(right - left, bottom - top).toInt(), Eraser.SIDE)
            val w = minOf(side, width)
            val h = minOf(side, height)
            return Surroundings(
                ((left + right - w) / 2).toInt().coerceIn(0, width - w),
                ((top + bottom - h) / 2).toInt().coerceIn(0, height - h), w, h,
            )
        }
    }
}

/**
 * Takes things out of one photo. Each needs the model only once: what it made up is kept, and fits the small
 * picture on screen as well as the full one. Slow, so call it in the background.
 */
internal class ObjectRemover(private val eraser: Eraser) {
    /** What the model made up for one removal. Places run from 0 to 1, so it fits the photo at any size. */
    private class Patch(val removal: Removal, val place: RectF, val picture: Bitmap?, val cover: FloatArray)

    /** May hold more than the edit uses, so that redoing a removal costs no work. */
    private var patches = emptyList<Patch>()
    private var madeFor: RawSettings? = null

    /** Whether [draw] can already show all of [edit], or with [anyRaw] something close to it. */
    @Synchronized fun isReady(edit: Edit, anyRaw: Boolean = false) =
        patches.take(edit.removals.size).map { it.removal } == edit.removals && (anyRaw || edit.removals.isEmpty() || madeFor == edit.raw)

    /** Works out what is missing for [edit]. [open] gives the full photo, as a bitmap this may draw on. */
    @Synchronized fun prepare(edit: Edit, open: () -> Bitmap) {
        if (isReady(edit)) return
        if (madeFor != edit.raw) patches = emptyList()
        madeFor = edit.raw
        // A later one may have been filled from an earlier one, so none stays after the first that differs.
        patches = patches.zip(edit.removals).takeWhile { (patch, removal) -> patch.removal == removal }.map { it.first }
        val photo = open()
        paste(photo, patches)
        for (removal in edit.removals.drop(patches.size)) {
            val patch = make(photo, removal)
            paste(photo, listOf(patch))
            patches = patches + patch
        }
        photo.recycle()
    }

    /** Draws what [prepare] made for [edit] over [photo], which must be one that can be drawn on. */
    @Synchronized fun draw(photo: Bitmap, edit: Edit) = paste(photo, patches.take(edit.removals.size))

    private fun make(photo: Bitmap, removal: Removal): Patch {
        val part = Surroundings.of(removal, photo.width, photo.height) ?: return Patch(removal, RectF(), null, FloatArray(0))
        val square = Bitmap.createBitmap(photo, part.left, part.top, part.width, part.height).shrink(SIDE, SIDE)
        val cover = cover(removal, part, photo.width, photo.height)
        val hole = BooleanArray(cover.size) { cover[it] >= 0.5f }
        val pixels = square.pixels()
        val picture = level(pixels, eraser.fill(pixels, hole), hole, SIDE)
        val soft = soften(cover)
        for (i in picture.indices) picture[i] = ((soft[i] * 255 + 0.5f).toInt() shl 24) or (picture[i] and 0xFFFFFF)
        val place = RectF(
            part.left.toFloat() / photo.width, part.top.toFloat() / photo.height,
            (part.left + part.width).toFloat() / photo.width, (part.top + part.height).toFloat() / photo.height,
        )
        return Patch(removal, place, Bitmap.createBitmap(picture, SIDE, SIDE, Bitmap.Config.ARGB_8888), soft)
    }

    /** Fades the cover out over its last few pixels, without ever reaching outside it. */
    private fun soften(cover: FloatArray): FloatArray {
        val blurred = blur(blur(cover, 1), SIDE)
        return FloatArray(cover.size) { ((blurred[it] - 0.5f) * 2).coerceIn(0f, 1f) * cover[it] }
    }

    private fun blur(from: FloatArray, step: Int) = FloatArray(from.size) { i ->
        val at = i / step % SIDE
        var sum = 0f
        for (d in -GROW..GROW) sum += from[i + ((at + d).coerceIn(0, SIDE - 1) - at) * step]
        sum / (2 * GROW + 1)
    }

    private fun paste(photo: Bitmap, patches: List<Patch>) {
        if (patches.none { it.picture != null }) return
        // Android drops a bitmap's gain map as soon as a Canvas is made for it.
        val gainmap = photo.gainmap
        val canvas = Canvas(photo)
        for (patch in patches) {
            val to = patch.place.let {
                RectF(it.left * photo.width, it.top * photo.height, it.right * photo.width, it.bottom * photo.height)
            }
            patch.picture?.let { canvas.drawBitmap(it, null as Rect?, to, Paint(Paint.FILTER_BITMAP_FLAG)) }
        }
        photo.gainmap = gainmap
        for (patch in patches) if (patch.picture != null) photo.fillGainmap(patch.place, patch.cover, SIDE)
    }

    companion object {
        private const val SIDE = Eraser.SIDE
        private const val GROW = 4

        /** The part of the photo that the inside of a ring may have. What the model makes up for more than this is a blur. */
        private const val LARGEST_RING = 0.2f

        /**
         * How much of each place in [part] is taken out of a photo of this size: 1 where the finger went, a little around
         * it, because fingers leave out edges and shadows, and inside a ring that is not too large.
         */
        fun cover(removal: Removal, part: Surroundings, width: Int, height: Int): FloatArray {
            val scaleX = SIDE.toFloat() / part.width
            val scaleY = SIDE.toFloat() / part.height
            val place = Placement(floatArrayOf(scaleX, 0f, -part.left * scaleX, 0f, scaleY, -part.top * scaleY), width, height)
            val mask = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
            val wider = removal.strokes.map { Stroke(Color.WHITE, it.size + 2 * GROW / place.unit, it.points) }
            MarkPainter.draw(Canvas(mask), wider, place)
            val cover = mask.pixels().let { pixels -> FloatArray(pixels.size) { (pixels[it] ushr 24) / 255f } }
            fillEnclosed(cover, SIDE, LARGEST_RING * width * scaleX * height * scaleY)
            return cover
        }
    }
}

private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

/**
 * A copy that can be drawn on. Android turns the gain map into colours along with the photo, and the grey one that
 * phones save then counts as black, which makes the photo look dull. So the copy gets the original gain map.
 */
internal fun Bitmap.drawableCopy(config: Bitmap.Config = checkNotNull(this.config)): Bitmap =
    copy(config, true).also { it.gainmap = gainmap }

/** Halves each side until it is close, because one large step would skip pixels. */
private fun Bitmap.shrink(newWidth: Int, newHeight: Int): Bitmap {
    fun step(from: Int, to: Int) = if (from >= to * 2) from / 2 else from
    var now = this
    while (now.width >= newWidth * 2 || now.height >= newHeight * 2) {
        now = Bitmap.createScaledBitmap(now, step(now.width, newWidth), step(now.height, newHeight), true)
    }
    return Bitmap.createScaledBitmap(now, newWidth, newHeight, true)
}
