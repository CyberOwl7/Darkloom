package app.darkloom.search

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import app.darkloom.engine.RawPictures
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Names what is in a photo and reads the writing in it, using models inside the app. */
internal class PhotoReader(context: Context) : Closeable {
    init {
        OnPhoneContext.startMlKit(context)
    }

    private val resolver = context.contentResolver
    private val labeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder().setConfidenceThreshold(LEAST_SURE).build(),
    )
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(photo: Photo): String {
        val uri = photo.uri
        val isRaw = "dng" in photo.mimeType
        val small = resolver.loadThumbnail(uri, Size(SMALL, SMALL), null)
            .let { if (isRaw) RawPictures.upright(resolver, uri, it) else it }
        val labels = labeler.process(InputImage.fromBitmap(small, 0)).await().map { it.text }
        // Opening a RAW file or a video at full size is slow, and Android's small picture is enough for large writing.
        val large = if (photo.isVideo || isRaw) small else decode(uri)
        val text = recognizer.process(InputImage.fromBitmap(large, 0)).await().text
        return (labels.joinToString(" ") + "\n" + text).take(MOST_CHARACTERS)
    }

    private fun decode(uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = LARGE.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1) {
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }

    override fun close() {
        labeler.close()
        recognizer.close()
    }

    private companion object {
        const val LEAST_SURE = 0.6f
        const val SMALL = 512
        /** Enough to read a page of print. */
        const val LARGE = 2048
        const val MOST_CHARACTERS = 20_000
    }
}

internal val Photo.uri: Uri
    get() = ContentUris.withAppendedId(
        if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        },
        id,
    )

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { result ->
    addOnSuccessListener { result.resume(it) }
    addOnFailureListener { result.resumeWithException(it) }
}
