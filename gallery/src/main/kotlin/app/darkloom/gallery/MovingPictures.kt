package app.darkloom.gallery

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import app.darkloom.core.AnimatedPng
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/**
 * Opens [item] if it is a picture that moves, and returns null for a still one. Goes by what is in the file, because
 * a name often says little: most WebP and PNG pictures are still, and downloads can have the wrong ending.
 * [longestSide] limits the size of what is kept in memory. Close the answer if it is [Closeable].
 */
internal fun openMovingPicture(resolver: ContentResolver, item: MediaItem, longestSide: Int): Drawable? {
    if (item.isVideo || item.isRaw) return null
    try {
        val file = ParcelFileDescriptor.AutoCloseInputStream(resolver.openFileDescriptor(item.uri, "r") ?: return null)
        var png: AnimatedPng? = null
        val kind = try {
            val head = ByteArray(64)
            file.channel.read(ByteBuffer.wrap(head), 0)
            movement(head).also { if (it == Movement.PNG) png = AnimatedPng.read(file.channel) }
        } finally {
            if (png == null) file.close()
        }
        png?.let {
            if (it.width.toLong() * it.height <= LARGEST_PNG) return AnimatedPngDrawable(it, file, longestSide)
            file.close()
            return null
        }
        if (kind != Movement.ANDROID) return null
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(resolver, item.uri)) { decoder, info, _ ->
            // Android would otherwise read the whole picture, which the still one on the screen already did.
            if (!info.isAnimated) throw NotMoving()
            decoder.setOnPartialImageListener { true }
        }
        return (drawable as? AnimatedImageDrawable)?.apply { repeatCount = AnimatedImageDrawable.REPEAT_INFINITE }
    } catch (_: IOException) {
        // It was deleted, or is damaged.
        return null
    } catch (_: SecurityException) {
        return null
    } catch (_: NotMoving) {
        return null
    }
}

/** In pixels. Each takes four bytes of memory, and a larger picture stays still. */
private const val LARGEST_PNG = 16_000_000L

private class NotMoving : RuntimeException()

internal enum class Movement { NONE, PNG, ANDROID }

/** What the first 64 bytes of a file say about movement: none, an own reader has to look closer, or Android's has to. */
internal fun movement(head: ByteArray): Movement {
    fun text(at: Int, size: Int) = String(head, at, size, Charsets.ISO_8859_1)
    return when {
        head.size < 64 -> Movement.NONE
        text(1, 3) == "PNG" -> Movement.PNG
        text(0, 4) == "GIF8" -> Movement.ANDROID
        text(0, 4) == "RIFF" && text(8, 8) == "WEBPVP8X" && head[20].toInt() and 2 != 0 -> Movement.ANDROID
        // HEIF and AVIF. The kinds that hold a series of pictures are named after the first one.
        text(4, 4) == "ftyp" -> {
            val end = ByteBuffer.wrap(head).getInt(0).coerceIn(12, 64)
            val names = listOf(text(8, 4)) + (16..end - 4 step 4).map { text(it, 4) }
            if (names.any { it in SERIES }) Movement.ANDROID else Movement.NONE
        }
        else -> Movement.NONE
    }
}

private val SERIES = setOf("msf1", "hevc", "hevx", "avis")

/** What moves in place of a still picture. Its changes only redraw the picture, and never lay out or compose anything. */
@Stable
internal class Motion : Drawable.Callback {
    private val main = Handler(Looper.getMainLooper())
    private var changes by mutableIntStateOf(0)
    var picture by mutableStateOf<Drawable?>(null)
        private set

    fun show(new: Drawable?) {
        pause()
        picture?.callback = null
        (picture as? Closeable)?.close()
        picture = new
        new?.callback = this
    }

    fun play() {
        (picture as? Animatable)?.start()
        // Nothing is scheduled while it rests, so the first new picture has to be asked for.
        changes++
    }

    fun pause() {
        (picture as? Animatable)?.stop()
    }

    /** Draws the moving picture over the whole of this space, or what is there already when nothing moves. */
    fun modifier(crop: Boolean): Modifier = Modifier.drawWithContent {
        val moving = picture
        changes
        if (moving == null || (moving is AnimatedPngDrawable && !moving.isReady)) {
            drawContent()
            return@drawWithContent
        }
        val across = size.width / moving.intrinsicWidth
        val down = size.height / moving.intrinsicHeight
        val scale = if (crop) max(across, down) else min(across, down)
        clipRect {
            drawIntoCanvas { canvas ->
                canvas.save()
                canvas.translate((size.width - moving.intrinsicWidth * scale) / 2, (size.height - moving.intrinsicHeight * scale) / 2)
                canvas.scale(scale, scale)
                moving.setBounds(0, 0, moving.intrinsicWidth, moving.intrinsicHeight)
                moving.draw(canvas.nativeCanvas)
                canvas.restore()
            }
        }
    }

    override fun invalidateDrawable(who: Drawable) {
        changes++
    }

    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
        main.postAtTime(what, who, `when`)
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        main.removeCallbacks(what, who)
    }
}

/** Plays an animated PNG, which Android cannot. */
internal class AnimatedPngDrawable(
    private val png: AnimatedPng,
    private val file: Closeable,
    longestSide: Int,
) : Drawable(), Animatable, Closeable {
    private val scale = min(1f, longestSide.toFloat() / max(png.width, png.height))
    private val width = (png.width * scale).toInt().coerceAtLeast(1)
    private val height = (png.height * scale).toInt().coerceAtLeast(1)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var job: Job? = null
    private var shown: Bitmap? = null

    // Everything from here to paintNext() is used by one thread at a time.
    private val whole by lazy { Bitmap.createBitmap(png.width, png.height, Bitmap.Config.ARGB_8888) }

    // One is on the screen and one may still be on its way there, so the next frame goes into a third.
    private val ready = arrayOfNulls<Bitmap>(3)
    private var turn = 0
    private var next = 0

    internal fun paintNext(): Pair<Bitmap, Int> {
        val frame = png.frames[next]
        val canvas = Canvas(whole)
        val place = Rect(frame.x, frame.y, frame.x + frame.width, frame.y + frame.height)
        if (next == 0) whole.eraseColor(0)
        next = (next + 1) % png.frames.size
        val before = if (frame.after == AnimatedPng.After.PUT_BACK) {
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(whole, place, Rect(0, 0, frame.width, frame.height), REPLACE)
            }
        } else {
            null
        }
        val bytes = png.png(frame)
        // A damaged frame is left out.
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let {
            canvas.drawBitmap(it, null, place, if (frame.replaces) REPLACE else null)
        }
        turn = (turn + 1) % ready.size
        val result = ready[turn] ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { ready[turn] = it }
        Canvas(result).drawBitmap(whole, null, Rect(0, 0, width, height), SHRINK)
        when (frame.after) {
            AnimatedPng.After.KEEP -> Unit
            AnimatedPng.After.CLEAR -> canvas.drawRect(place, CLEAR)
            AnimatedPng.After.PUT_BACK -> canvas.drawBitmap(before!!, null, place, REPLACE)
        }
        return result to frame.delayMs
    }

    override fun start() {
        if (isRunning) return
        job = PAINTING.launch {
            var due = SystemClock.uptimeMillis()
            while (true) {
                val (picture, delayMs) = try {
                    paintNext()
                } catch (_: IOException) {
                    break
                }
                delay(due - SystemClock.uptimeMillis())
                withContext(Dispatchers.Main) {
                    shown = picture
                    invalidateSelf()
                }
                // When painting cannot keep up, it plays slower instead of skipping.
                due = max(due, SystemClock.uptimeMillis() - delayMs) + delayMs
            }
        }
    }

    override fun stop() {
        job?.cancel()
        job = null
    }

    override fun isRunning() = job?.isActive == true

    override fun close() {
        stop()
        // After the frame that may be being read right now.
        PAINTING.launch { file.close() }
    }

    override fun draw(canvas: Canvas) {
        shown?.let { canvas.drawBitmap(it, null, bounds, paint) }
    }

    /** Whether there is anything to draw yet. */
    val isReady get() = shown != null

    override fun getIntrinsicWidth() = width
    override fun getIntrinsicHeight() = height
    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }
    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        /** One frame at a time, so that a picture's own frames never mix and many of them cannot fill the processor. */
        val PAINTING = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
        val REPLACE = Paint().apply { blendMode = BlendMode.SRC }
        val SHRINK = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.SRC }
        val CLEAR = Paint().apply { blendMode = BlendMode.CLEAR }
    }
}
