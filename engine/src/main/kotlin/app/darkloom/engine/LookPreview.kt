package app.darkloom.engine

import android.util.Log
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import app.darkloom.core.Look

/**
 * Shows the camera through the look without a CameraX effect, because CameraX refuses effects while
 * it takes Ultra HDR or RAW photos. Give it to the preview as its surface provider. [look] is read on
 * every frame. [onSample] gets a small copy of a frame before the look, a few times a second. Both
 * run on this class's own thread. [onPicture] gets a larger copy, see [LivePicture], on a thread where it may
 * take its time. Call [close] once the camera has been unbound for good.
 */
class LookPreview(
    look: () -> Look,
    onSample: ((IntArray) -> Unit)? = null,
    onPicture: ((LivePicture) -> Unit)? = null,
    private val onError: (Throwable) -> Unit = { Log.e("LookPreview", "Camera look failed", it) },
) : Preview.SurfaceProvider, AutoCloseable {
    private val frames = LiveFrames(look, onFrameStats = {}, onSample, onPicture = onPicture)
    private val screens = mutableSetOf<Surface>()

    override fun onSurfaceRequested(request: SurfaceRequest) {
        val accepted = frames.execute {
            try {
                frames.addInput(request)
            } catch (e: Exception) {
                request.willNotProvideSurface()
                onError(e)
            }
        }
        if (!accepted) request.willNotProvideSurface()
    }

    /**
     * Draws every frame to [surface] too. The picture is upright for the phone's natural position
     * and mirrored for a front camera, as Android's own camera preview is.
     */
    fun addScreen(surface: Surface, width: Int, height: Int) {
        frames.execute {
            if (frames.closed) return@execute
            try {
                frames.renderer.addOutput(surface, surface, width, height)
                screens += surface
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    /** Release the surface only after [onRemoved], which runs on another thread. */
    fun removeScreen(surface: Surface, onRemoved: () -> Unit) {
        val accepted = frames.execute {
            if (screens.remove(surface)) frames.renderer.removeOutput(surface)
            onRemoved()
        }
        if (!accepted) onRemoved()
    }

    override fun close() = frames.close {
        screens.forEach(frames.renderer::removeOutput)
        screens.clear()
    }
}
