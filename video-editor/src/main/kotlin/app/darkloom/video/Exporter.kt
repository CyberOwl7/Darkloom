package app.darkloom.video

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Saves the finished video as a new file. Cancelling stops the export and leaves nothing behind. */
@OptIn(UnstableApi::class)
internal object Exporter {

    /** [smaller] is true if the phone's encoder could not manage the full size, which Media3 otherwise hides. */
    class Saved(val uri: Uri, val smaller: Boolean)

    /** Returns the new video in Movies/Darkloom. [onProgress] gets 0 to 100. */
    suspend fun export(context: Context, edit: VideoEdit, onProgress: (Int) -> Unit): Saved {
        val file = File(context.cacheDir, "video-export-${System.nanoTime()}.mp4")
        try {
            val result = write(context, edit, file, onProgress)
            // The encoder may work on the picture sideways, so only the shorter sides are compared.
            val smaller = minOf(result.width, result.height) < minOf(edit.width, edit.height) / 2 * 2
            return Saved(withContext(Dispatchers.IO) { publish(context, file) }, smaller)
        } finally {
            file.delete()
        }
    }

    /** Transformer belongs to one thread with a looper, so this stays on the main thread. */
    suspend fun write(context: Context, edit: VideoEdit, file: File, onProgress: (Int) -> Unit = {}): ExportResult =
        withContext(Dispatchers.Main) {
            coroutineScope {
                val transformer = Transformer.Builder(context)
                    // Media3 otherwise reports each export to Android's own usage statistics.
                    .setUsePlatformDiagnostics(false)
                    .build()
                val progress = launch {
                    val holder = ProgressHolder()
                    while (true) {
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                        delay(200)
                    }
                }
                val finished = suspendCancellableCoroutine { done ->
                    transformer.addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) = done.resume(result)

                        override fun onError(composition: Composition, result: ExportResult, exception: ExportException) =
                            done.resumeWithException(exception)
                    })
                    done.invokeOnCancellation { transformer.cancel() }
                    transformer.start(edit.toComposition(), file.path)
                }
                progress.cancel()
                finished
            }
        }

    private fun publish(context: Context, file: File): Uri {
        val resolver = context.contentResolver
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Darkloom_$now.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.DATE_TAKEN, now)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Darkloom")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val target = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)) {
            "Android gave no place to save the video"
        }
        try {
            checkNotNull(resolver.openOutputStream(target)).use { out -> file.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(target, values, null, null)
            return target
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
    }
}
