package app.darkloom.camera

import android.os.SystemClock
import android.util.Size
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import app.darkloom.engine.LivePicture
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/** Looks for something in the live picture, such as a QR code. `app` fills it in. Only photo mode uses it. */
interface FrameReader {
    /** Kept in Compose state, because the camera opens again when it changes. */
    val isOn: Boolean

    /** Called a few times a second in the background, never twice at once. The picture may be turned or mirrored. */
    fun read(picture: LivePicture)
}

/** Lets each of [watchers] see every frame in turn. Large frames are for reading, small ones only for measuring light. */
internal fun frameWatching(large: Boolean, watchers: List<(ImageProxy) -> Unit>): ImageAnalysis {
    val size = if (large) {
        ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
    } else {
        ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
    }
    return ImageAnalysis.Builder()
        .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(size).build())
        .build()
        .apply {
            setAnalyzer(Dispatchers.Default.asExecutor()) { frame -> frame.use { watchers.forEach { watch -> watch(it) } } }
        }
}

internal fun readingFrames(read: (LivePicture) -> Unit): (ImageProxy) -> Unit {
    // Only the analysis uses it, one frame at a time.
    var nextMs = 0L
    return { frame ->
        if (SystemClock.uptimeMillis() >= nextMs) {
            val plane = frame.planes[0]
            read(LivePicture(withoutGaps(plane.buffer, plane.rowStride, plane.pixelStride, frame.width, frame.height), frame.width, frame.height))
            nextMs = SystemClock.uptimeMillis() + READ_EVERY_MS
        }
    }
}

/** Cameras may leave space after each row, and between the pixels. */
internal fun withoutGaps(buffer: ByteBuffer, rowStride: Int, pixelStride: Int, width: Int, height: Int): ByteArray {
    val source = buffer.duplicate()
    val greys = ByteArray(width * height)
    for (y in 0 until height) {
        if (pixelStride == 1) {
            source.position(y * rowStride)
            source.get(greys, y * width, width)
        } else {
            for (x in 0 until width) greys[y * width + x] = source.get(y * rowStride + x * pixelStride)
        }
    }
    return greys
}

private const val READ_EVERY_MS = 250L
