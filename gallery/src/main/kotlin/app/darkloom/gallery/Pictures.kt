package app.darkloom.gallery

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val THUMBNAIL_PIXELS = 320

/** Asks for the small picture Android already keeps for a photo or video. [version] changes with the file. */
data class Thumbnail(val uri: Uri, val version: Long)

val MediaItem.thumbnail get() = Thumbnail(uri, modifiedS)

/** Loads the grid's thumbnails and the viewer's full pictures. */
fun pictureLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
    .components {
        add(Keyer<Thumbnail> { data, _ -> "thumbnail:${data.uri}:${data.version}" })
        add(Fetcher.Factory<Thumbnail> { data, _, _ -> ThumbnailFetcher(context.contentResolver, data) })
    }
    .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.25).build() }
    // More at once only queues inside Android's media service and delays the newest rows.
    .fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(6))
    .build()

private class ThumbnailFetcher(private val resolver: ContentResolver, private val data: Thumbnail) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bitmap = load()
        return ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    /** Scrolling past a cell cancels its load inside the media service too. */
    private suspend fun load(): Bitmap = suspendCancellableCoroutine { result ->
        val signal = CancellationSignal()
        result.invokeOnCancellation { signal.cancel() }
        try {
            val bitmap = resolver.loadThumbnail(data.uri, Size(THUMBNAIL_PIXELS, THUMBNAIL_PIXELS), signal)
            // Moves the picture to the GPU here, not in the middle of drawing a frame.
            result.resume(bitmap.copy(Bitmap.Config.HARDWARE, false) ?: bitmap)
        } catch (e: Exception) {
            result.resumeWithException(e)
        }
    }
}
