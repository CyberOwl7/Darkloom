package app.darkloom.gallery

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.Closeable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** How long the grid lies still before anything in it starts to move. */
private const val REST_MS = 250L

/** All moving pictures on the screen together, in pixels. Past this the next ones stay still, which spares the battery. */
private const val MOST_PIXELS = 8_000_000L
private const val LONGEST_THUMBNAIL = 640

/**
 * Moves the thumbnails on the screen while the grid rests. While it scrolls, each holds the picture it had.
 * Nothing of a private folder ([isPrivate]) is stored.
 */
@Composable
internal fun rememberMovingThumbnails(
    state: LazyGridState,
    entries: List<GridEntry>,
    playing: Boolean,
    isPrivate: Boolean,
): MovingThumbnails {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val moving = remember(isPrivate) { MovingThumbnails(context, isPrivate) }
    DisposableEffect(moving) { onDispose { moving.clear() } }
    LaunchedEffect(state, moving, entries, playing) {
        if (!playing) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                snapshotFlow {
                    if (state.isScrollInProgress) emptyList() else state.layoutInfo.visibleItemsInfo.map { it.index }
                }.distinctUntilChanged().collectLatest { visible ->
                    moving.pause()
                    if (visible.isNotEmpty()) {
                        delay(REST_MS)
                        moving.play(visible.mapNotNull { (entries.getOrNull(it) as? GridEntry.Photo)?.item })
                    }
                }
            } finally {
                moving.pause()
            }
        }
    }
    return moving
}

/** Runs [use] with what [open] finds, if anything, also taking care of it when this is cancelled in between. */
internal suspend fun withPicture(open: suspend () -> Drawable?, use: suspend (Drawable) -> Unit) {
    var picture: Drawable? = null
    try {
        withContext(Dispatchers.IO) { picture = open() }
        picture?.let {
            use(it)
            // From here on it belongs to whoever took it.
            picture = null
        }
    } finally {
        (picture as? Closeable)?.close()
    }
}

internal class MovingThumbnails(private val context: Context, private val isPrivate: Boolean) {
    private val motions = HashMap<Long, Motion>()
    private val shown = HashMap<Long, MediaItem>()

    /** Known not to move, so they are not opened again each time the grid comes to rest. */
    private val still = HashSet<Pair<Long, Long>>()

    fun of(item: MediaItem): Motion = motions.getOrPut(item.id) { Motion() }

    suspend fun play(visible: List<MediaItem>) {
        val now = visible.associateBy { it.id }
        shown.values.removeAll { old ->
            (now[old.id]?.modifiedS != old.modifiedS).also { gone -> if (gone) of(old).show(null) }
        }
        // Android's settings "Remove animations" and "Battery saver" hold these still too.
        if (!ValueAnimator.areAnimatorsEnabled() || context.getSystemService(PowerManager::class.java).isPowerSaveMode) return
        shown.values.forEach { of(it).play() }
        var pixels = shown.values.sumOf { if (it.isVideo) 0 else of(it).picture.pixels }
        // Pictures first, because making a video's moments takes longer.
        for (item in visible.sortedBy { it.isVideo }) {
            val version = item.id to item.modifiedS
            if (item.id in shown || version in still) continue
            var found = false
            withPicture({
                if (item.isVideo) VideoMoments.open(context, item, store = !isPrivate) else openMovingPicture(context.contentResolver, item, LONGEST_THUMBNAIL)
            }) { picture ->
                found = true
                if (!item.isVideo && pixels + picture.pixels > MOST_PIXELS) {
                    (picture as? Closeable)?.close()
                    return@withPicture
                }
                if (!item.isVideo) pixels += picture.pixels
                shown[item.id] = item
                of(item).apply {
                    show(picture)
                    play()
                }
            }
            if (!found) still += version
        }
    }

    fun pause() = shown.values.forEach { of(it).pause() }

    fun clear() {
        shown.values.forEach { of(it).show(null) }
        shown.clear()
    }

    private val Drawable?.pixels get() = if (this == null) 0L else intrinsicWidth.toLong() * intrinsicHeight
}

/**
 * A few moments from all through a video, shown one after another. They cost far less than playing it, so every video
 * on the screen can move at once. They are kept in the app's own cache, side by side in one picture per video.
 */
internal object VideoMoments {
    const val COUNT = 6
    private const val SIDE = 320

    private fun folder(context: Context) = File(context.cacheDir, "video-moments")

    suspend fun open(context: Context, item: MediaItem, store: Boolean): Drawable? {
        if (!store) return make(context, item)?.let(::MomentsDrawable)
        val file = File(folder(context), "${item.id}-${item.modifiedS}.webp")
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val kept = if (file.exists()) BitmapFactory.decodeFile(file.path, options) else null
        val strip = kept ?: make(context, item)?.also { new ->
            file.parentFile?.mkdirs()
            // Written beside it first, so that a half-written file is never read.
            val part = File(file.path + ".part")
            part.outputStream().use { new.compress(Bitmap.CompressFormat.WEBP_LOSSY, 75, it) }
            part.renameTo(file)
        }
        return strip?.let(::MomentsDrawable)
    }

    private suspend fun make(context: Context, item: MediaItem): Bitmap? {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, item.uri)
            fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0
            val durationMs = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (durationMs <= 0 || width <= 0 || height <= 0) return null
            // Android fits the picture into a square this size, and its shorter side has to fill the thumbnail.
            val longest = (SIDE * max(width, height) / min(width, height)).coerceAtMost(SIDE * 4L).toInt()
            // Whole pictures can lie ten seconds apart in a file. Exact ones take longer to read, so only short videos get them.
            val exact = if (durationMs < 60_000) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val strip = Bitmap.createBitmap(SIDE, SIDE * COUNT, Bitmap.Config.RGB_565)
            val canvas = Canvas(strip)
            val smooth = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            for (i in 0 until COUNT) {
                currentCoroutineContext().ensureActive()
                val at = durationMs * 1000 * (2 * i + 1) / (2 * COUNT)
                val moment = reader.getScaledFrameAtTime(at, exact, longest, longest) ?: return null
                val side = min(moment.width, moment.height)
                val left = (moment.width - side) / 2
                val top = (moment.height - side) / 2
                canvas.drawBitmap(
                    moment, Rect(left, top, left + side, top + side), Rect(0, i * SIDE, SIDE, (i + 1) * SIDE), smooth,
                )
            }
            return strip
        } catch (_: RuntimeException) {
            // Android cannot read this video.
            return null
        } finally {
            reader.release()
        }
    }

    /** Deletes the moments of videos that are not in the library any more, so nothing stays of one that was deleted or made private. */
    fun forgetOthers(context: Context, items: List<MediaItem>) {
        val files = folder(context).listFiles() ?: return
        val ids = items.filter { it.isVideo }.mapTo(HashSet()) { "${it.id}-${it.modifiedS}.webp" }
        for (file in files) if (file.name.removeSuffix(".part") !in ids) file.delete()
    }
}

/** Every one on the screen changes at the same time, so together they ask for about one new picture a second. */
private class MomentsDrawable(private val strip: Bitmap) : Drawable(), Animatable {
    private val side = strip.width
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var running = false
    private var at = 0
    private val change = Runnable { invalidateSelf() }

    override fun draw(canvas: Canvas) {
        if (running) {
            val now = SystemClock.uptimeMillis()
            at = (now / EACH_MS % VideoMoments.COUNT).toInt()
            unscheduleSelf(change)
            scheduleSelf(change, (now / EACH_MS + 1) * EACH_MS)
        }
        canvas.drawBitmap(strip, Rect(0, at * side, side, (at + 1) * side), bounds, paint)
    }

    override fun start() {
        running = true
        invalidateSelf()
    }

    override fun stop() {
        running = false
        unscheduleSelf(change)
    }

    override fun isRunning() = running
    override fun getIntrinsicWidth() = side
    override fun getIntrinsicHeight() = side
    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }
    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE

    private companion object {
        const val EACH_MS = 900L
    }
}
