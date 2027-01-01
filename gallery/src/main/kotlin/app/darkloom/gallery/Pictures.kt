package app.darkloom.gallery

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import app.darkloom.engine.RawPictures
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.size.pxOrElse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val THUMBNAIL_PIXELS = 320
private const val LARGEST_RAW = 4096

/** Asks for the small picture Android already keeps for a photo or video. [version] changes with the file. */
data class Thumbnail(val uri: Uri, val version: Long, val isRaw: Boolean)

/** Asks for a whole RAW photo, which Coil would show lying on its side. */
data class RawPhoto(val uri: Uri)

val MediaItem.thumbnail get() = Thumbnail(uri, modifiedS, isRaw)

/** What the viewer loads. */
val MediaItem.picture: Any get() = if (isRaw) RawPhoto(uri) else uri

/** Loads the grid's thumbnails and the viewer's full pictures. */
fun pictureLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
    .components {
        add(Keyer<Thumbnail> { data, _ -> "thumbnail:${data.uri}:${data.version}" })
        add(Keyer<RawPhoto> { data, _ -> "raw:${data.uri}" })
        add(
            Fetcher.Factory<RawPhoto> { data, options, _ ->
                Fetcher {
                    val (width, height) = options.size
                    val longest = maxOf(width.pxOrElse { LARGEST_RAW }, height.pxOrElse { LARGEST_RAW })
                    val bitmap = RawPictures.open(context.contentResolver, data.uri, longest.coerceAtMost(LARGEST_RAW))
                    ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
                }
            },
        )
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
            val picture = resolver.loadThumbnail(data.uri, Size(THUMBNAIL_PIXELS, THUMBNAIL_PIXELS), signal)
            result.resume(if (data.isRaw) RawPictures.upright(resolver, data.uri, picture) else picture)
        } catch (e: Exception) {
            result.resumeWithException(e)
        }
    }
}
