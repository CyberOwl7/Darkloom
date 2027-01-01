package app.darkloom.video

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** A video file as it looks on screen, after any rotation. */
internal data class VideoInfo(val clip: Clip, val width: Int, val height: Int)

/** Reads the user's files and keeps their unfinished edits. Everything here is slow: call it off the main thread. */
internal class VideoFiles(private val context: Context) {

    /** Null if this phone cannot read the file as a video. */
    fun readVideo(uri: Uri): VideoInfo? = read(uri) { file ->
        fun number(key: Int) = file.extractMetadata(key)?.toLongOrNull()
        val length = number(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: return@read null
        val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: return@read null
        val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: return@read null
        if (length <= 0 || width <= 0 || height <= 0) return@read null
        val sideways = (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0) % 180 != 0L
        VideoInfo(
            Clip(
                uri.toString(), length,
                hlg = number(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER) == MediaFormat.COLOR_TRANSFER_HLG.toLong(),
            ),
            width = if (sideways) height else width,
            height = if (sideways) width else height,
        )
    }

    fun readMusic(uri: Uri): Music? = read(uri) { file ->
        val length = file.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        if (length == null || length <= 0 || file.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes") {
            return@read null
        }
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        Music(uri.toString(), name ?: "Music", length)
    }

    /** Lets a picked file still open after the phone restarts, so a saved edit keeps working. */
    fun keepAccess(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some apps only lend a file for now. The edit then works until the phone restarts.
        }
    }

    /** One frame, at most [size] pixels wide and tall. [exact] frames take much longer than nearby key frames. */
    fun frame(uri: String, timeMs: Long, size: Int, exact: Boolean): Bitmap? = read(Uri.parse(uri)) {
        it.getScaledFrameAtTime(
            timeMs * 1000,
            if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            size, size,
        )
    }

    private fun <T> read(uri: Uri, block: (MediaMetadataRetriever) -> T?): T? = try {
        MediaMetadataRetriever().use {
            it.setDataSource(context, uri)
            block(it)
        }
    } catch (_: Exception) {
        // The retriever throws many kinds of exception for files that are missing, damaged or of an unknown kind.
        null
    }

    // Unfinished edits, one for each video that was opened from the gallery.

    fun save(original: Uri, edit: VideoEdit) {
        val file = AtomicFile(savedFile(original).apply { parentFile?.mkdirs() })
        val out = file.startWrite()
        try {
            out.write(JSON.encodeToString(edit).encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    /** The edit as the user left it, without clips or music that no longer exist. */
    fun load(original: Uri): VideoEdit? {
        val saved = try {
            JSON.decodeFromString<VideoEdit>(AtomicFile(savedFile(original)).readFully().decodeToString())
        } catch (_: java.io.IOException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        val missing = (saved.clips.map { it.uri } + listOfNotNull(saved.music?.uri)).toSet().filterNot(::exists)
        val gone = saved.clips.filter { it.uri in missing }
        if (gone.size == saved.clips.size) return null
        return gone.fold(saved) { edit, clip -> edit.remove(clip.id) }
            .let { if (it.music?.uri in missing) it.copy(music = null) else it }
    }

    private fun exists(uri: String): Boolean = try {
        context.contentResolver.openAssetFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
    } catch (_: java.io.IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun savedFile(original: Uri): File {
        val name = MessageDigest.getInstance("SHA-256").digest(original.toString().encodeToByteArray()).toHexString()
        return File(File(context.filesDir, "video-edits"), "$name.json")
    }

    private companion object {
        /** Ignoring unknown names lets an older version of the app open a newer edit. */
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
