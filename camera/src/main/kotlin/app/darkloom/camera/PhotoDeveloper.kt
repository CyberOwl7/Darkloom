package app.darkloom.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import app.darkloom.core.Glow
import app.darkloom.core.Look
import app.darkloom.core.Scene
import app.darkloom.core.Shot
import app.darkloom.engine.PhotoDetails
import app.darkloom.engine.PhotoRenderer
import app.darkloom.engine.addGlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Applies a look to photos fresh from the camera and puts them in the photo library. Each one waits
 * in the app's own storage until it is in the library, so no failure along the way loses it.
 */
internal class PhotoDeveloper(private val context: Context, private val folder: String) {
    private val resolver = context.contentResolver
    private val waiting = File(context.filesDir, "captures")
    // Full-size photos are large, so only one is worked on at a time.
    private val oneAtATime = Mutex()
    private val current = mutableSetOf<File>()

    /** Where the camera should save the next photo. */
    fun newFile(name: String): File {
        waiting.mkdirs()
        return File(waiting, "$name.jpg").also { synchronized(current) { current += it } }
    }

    /**
     * Keeps [photo] in [capture] and frees its memory. Then it gets its [look], or goes into the library as it is.
     * Returns its place there, or null if it could not be saved yet.
     */
    suspend fun keep(photo: Bitmap, shot: Shot, capture: File, look: ((Scene) -> Look)?): Uri? {
        val written = withContext(Dispatchers.IO) {
            try {
                capture.outputStream().use { photo.compress(Bitmap.CompressFormat.JPEG, if (look == null) JPEG_QUALITY else 100, it) }
                    .also { if (it) PhotoDetails.add(capture, shot) }
            } catch (e: IOException) {
                Log.e(TAG, "The photo could not be kept", e)
                false
            } finally {
                photo.recycle()
            }
        }
        if (!written) {
            capture.delete()
            forget(capture)
            return null
        }
        if (look != null) return develop(capture, look)
        return withContext(Dispatchers.IO) {
            publish(capture)?.also { capture.delete() }.also { forget(capture) }
        }
    }

    /** Call this for a [newFile] that will not be used after all. */
    fun forget(capture: File) {
        synchronized(current) { current -= capture }
    }

    /** Returns the photo's place in the library, or null if it could not be saved there yet. */
    suspend fun develop(capture: File, look: (Scene) -> Look): Uri? = withContext(Dispatchers.IO) {
        oneAtATime.withLock {
            val finished = File(context.cacheDir, capture.name)
            try {
                val developed = try {
                    render(capture, finished, look)
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Saving the photo without its look", e)
                    false
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "Saving the photo without its look", e)
                    false
                }
                publish(if (developed) finished else capture)?.also { capture.delete() }
            } finally {
                finished.delete()
                forget(capture)
            }
        }
    }

    /**
     * Saves photos left behind when the app was stopped half way. They go in as the camera made them,
     * so a photo that somehow stops the app cannot do so again. Returns the last one.
     */
    suspend fun saveLeftovers(): Uri? = withContext(Dispatchers.IO) {
        oneAtATime.withLock {
            waiting.listFiles().orEmpty()
                .filter { it.extension == "jpg" && it.length() > 0 && synchronized(current) { it !in current } }
                .sorted()
                .mapNotNull { file -> publish(file)?.also { file.delete() } }
                .lastOrNull()
        }
    }

    private fun render(capture: File, finished: File, look: (Scene) -> Look) {
        val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(capture)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val small = Bitmap.createScaledBitmap(photo, 64, 64, true)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val scene = Scene.of(pixels)
        val result = PhotoRenderer().render(photo, look(scene))
        // Night modes and some phones supply no gain map.
        if (!result.hasGainmap()) result.addGlow(Glow.stops(scene))
        photo.recycle()
        finished.outputStream().use {
            check(result.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) { "The photo could not be encoded" }
        }
        result.recycle()
        PhotoDetails.copy(from = { capture.inputStream() }, to = finished)
    }

    private fun publish(file: File): Uri? {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, file.name)
            put(MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaColumns.RELATIVE_PATH, folder)
            put(MediaColumns.IS_PENDING, 1)
        }
        var target: Uri? = null
        return try {
            target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            (resolver.openOutputStream(target) ?: throw IOException("No access to the new photo")).use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            resolver.update(target, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
            target
        } catch (e: Exception) {
            // A full phone, for one. The capture stays where it is and is tried again next time.
            Log.e(TAG, "The photo could not be added to the library", e)
            target?.let { resolver.delete(it, null, null) }
            null
        }
    }

    private companion object {
        const val TAG = "PhotoDeveloper"
        const val JPEG_QUALITY = 95
    }
}
