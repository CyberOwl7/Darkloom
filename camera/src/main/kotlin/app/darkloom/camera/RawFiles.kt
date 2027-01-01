package app.darkloom.camera

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Size
import androidx.camera.camera2.interop.camera2Interop
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.core.CameraInfo
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer

internal const val RAW_TYPE = "image/x-adobe-dng"

/**
 * Takes a RAW photo (DNG) and its JPEG. CameraX can save both itself, but gives every DNG the time, exposure and
 * white balance of the first one, because it makes one [DngCreator] and keeps it.
 */
internal class RawFiles(
    private val resolver: ContentResolver,
    private val lensCharacteristics: (String) -> CameraCharacteristics,
) {
    private val results = StillResults()

    /** Call this while setting up the camera: a DNG needs what the camera reports about its photo. */
    fun listen(builder: ImageCapture.Builder) {
        builder.camera2Interop { stillCaptureCallback = results }
    }

    /**
     * Returns the files it could save, at most two. [lensId] is the lens that was opened by itself, if any: its
     * DNG needs its own colours and noise. [newFile] describes a file from its extension and type.
     */
    suspend fun take(
        capture: ImageCapture,
        camera: CameraInfo,
        lensId: String?,
        newFile: (extension: String, mimeType: String) -> ContentValues,
    ): List<Uri> {
        val saved = mutableListOf<Uri>()
        val characteristics = if (lensId == null) camera.cameraCharacteristics else lensCharacteristics(lensId)
        capture.takeBoth().flowOn(Dispatchers.Main).collect { photo ->
            val uri = when (photo) {
                is Taken.Jpeg -> save(newFile("jpg", "image/jpeg"), photo.orientation) { it.write(photo.bytes) }
                is Taken.Raw -> results.at(photo.timestamp, lensId)?.let { result ->
                    save(newFile("dng", RAW_TYPE)) { photo.writeDng(it, characteristics, result) }
                }
            }
            if (uri != null) saved += uri
        }
        return saved
    }

    /** Hidden from other apps until it is complete. [orientation] is set only if given. */
    private fun save(file: ContentValues, orientation: Int? = null, write: (OutputStream) -> Unit): Uri? {
        file.put(MediaColumns.IS_PENDING, 1)
        var uri: Uri? = null
        try {
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, file) ?: return null
            (resolver.openOutputStream(uri) ?: throw IOException("No file")).use(write)
            if (orientation != null) {
                (resolver.openFileDescriptor(uri, "rw") ?: throw IOException("No file")).use {
                    ExifInterface(it.fileDescriptor).apply {
                        setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                        saveAttributes()
                    }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (_: IOException) {
        } catch (_: RuntimeException) {
            // MediaStore and DngCreator report full storage and missing details in several ways.
        } catch (_: AssertionError) {
            // DngCreator throws this for a picture size it did not expect.
        }
        if (uri != null) resolver.delete(uri, null, null)
        return null
    }
}

/** A photo copied out of the camera's memory. */
private sealed interface Taken {
    /** [orientation] is null if [bytes] already say how the photo is turned. */
    class Jpeg(val bytes: ByteArray, val orientation: Int?) : Taken

    class Raw(val pixels: ByteBuffer, val size: Size, val orientation: Int, val timestamp: Long) : Taken {
        fun writeDng(out: OutputStream, camera: CameraCharacteristics, result: CaptureResult) {
            DngCreator(camera, result).use {
                it.setOrientation(orientation)
                it.writeByteBuffer(out, size, pixels, 0)
            }
        }
    }
}

/** Ends after both photos, or earlier if the camera fails. */
private fun ImageCapture.takeBoth(): Flow<Taken> = callbackFlow {
    // One at a time, and off the main thread because a RAW photo is large.
    val executor = Dispatchers.IO.limitedParallelism(1).asExecutor()
    takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
        private var left = 2

        override fun onCaptureSuccess(image: ImageProxy) {
            // Copied at once, because the camera takes its memory back when it closes.
            try {
                trySend(image.use { it.copy() })
            } catch (_: IllegalStateException) {
                // It already has.
            }
            if (--left == 0) close()
        }

        override fun onError(exception: ImageCaptureException) {
            close()
        }
    })
    awaitClose()
}

private fun ImageProxy.copy(): Taken {
    val plane = planes[0]
    val orientation = exifOrientation(imageInfo.rotationDegrees)
    if (format == ImageFormat.RAW_SENSOR) {
        val pixels = packRows(plane.buffer, plane.rowStride, rowBytes = width * 2, rows = height)
        return Taken.Raw(pixels, Size(width, height), orientation, imageInfo.timestamp)
    }
    val bytes = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
    val current = ExifInterface(ByteArrayInputStream(bytes))
        .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    return Taken.Jpeg(bytes, orientation.takeIf { it != current })
}

/** Leaves out the unused bytes a camera may put after each row, which [DngCreator] does not expect. */
internal fun packRows(source: ByteBuffer, rowStride: Int, rowBytes: Int, rows: Int): ByteBuffer {
    val from = source.duplicate()
    val packed = ByteBuffer.allocate(rowBytes * rows)
    for (row in 0 until rows) {
        from.limit(row * rowStride + rowBytes).position(row * rowStride)
        packed.put(from)
    }
    packed.rewind()
    return packed
}

internal fun exifOrientation(degrees: Int) = when (degrees) {
    90 -> ExifInterface.ORIENTATION_ROTATE_90
    180 -> ExifInterface.ORIENTATION_ROTATE_180
    270 -> ExifInterface.ORIENTATION_ROTATE_270
    else -> ExifInterface.ORIENTATION_NORMAL
}

/** What the camera reports about the last few photos. It can arrive before or after the photo itself. */
private class StillResults : CameraCaptureSession.CaptureCallback() {
    private val latest = MutableStateFlow(emptyList<TotalCaptureResult>())

    override fun onCaptureCompleted(
        session: CameraCaptureSession,
        request: CaptureRequest,
        result: TotalCaptureResult,
    ) {
        if (request.get(CaptureRequest.CONTROL_CAPTURE_INTENT) != CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) return
        latest.update { (it + result).takeLast(4) }
    }

    suspend fun at(timestamp: Long, lensId: String?): TotalCaptureResult? = withTimeoutOrNull(2_000) {
        latest.mapNotNull { all ->
            // Two lenses can report slightly different times for one photo.
            all.find { it.of(lensId).get(CaptureResult.SENSOR_TIMESTAMP) == timestamp }
                ?: all.find { it.get(CaptureResult.SENSOR_TIMESTAMP) == timestamp }
        }.first().of(lensId)
    }
}
