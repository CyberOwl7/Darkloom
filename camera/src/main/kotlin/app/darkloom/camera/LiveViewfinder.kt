package app.darkloom.camera

import android.view.Surface
import androidx.camera.viewfinder.compose.Viewfinder
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.camera.viewfinder.core.TransformationInfo
import androidx.camera.viewfinder.core.ViewfinderSurfaceRequest
import androidx.camera.viewfinder.core.ZoomGestureDetector
import androidx.camera.viewfinder.core.ZoomGestureDetector.ZoomEvent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import app.darkloom.engine.LookPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Shows a [LiveView] and answers touch the way CameraXViewfinder does for a plain preview. */
@Composable
internal fun LiveViewfinder(model: CameraModel, live: LiveView, onTapToFocus: (Offset) -> Unit) {
    val view = LocalView.current
    val rotation = key(LocalConfiguration.current) { view.display?.rotation ?: Surface.ROTATION_0 }
    val request = remember(live) {
        // The embedded kind turns the picture along with the screen by itself.
        ViewfinderSurfaceRequest(live.width, live.height, ImplementationMode.EMBEDDED, "${System.identityHashCode(live)}")
    }
    val currentOnTap by rememberUpdatedState(onTapToFocus)
    val canFocus = model.manual.focus == null
    val focus = if (!canFocus) Modifier else Modifier.pointerInput(live, rotation) {
        detectTapGestures { place ->
            val display = view.display ?: return@detectTapGestures
            val onItsSide = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
            val pictureWidth = if (onItsSide) live.height else live.width
            val pictureHeight = if (onItsSide) live.width else live.height
            val scale = minOf(size.width / pictureWidth.toFloat(), size.height / pictureHeight.toFloat())
            val width = pictureWidth * scale
            val height = pictureHeight * scale
            val x = place.x - (size.width - width) / 2
            val y = place.y - (size.height - height) / 2
            // The black bars beside the picture are not part of the scene.
            if (x !in 0f..width || y !in 0f..height) return@detectTapGestures
            currentOnTap(place)
            model.focusAt(x, y, width, height, display)
        }
    }
    Viewfinder(
        surfaceRequest = request,
        modifier = Modifier.fillMaxSize().then(focus).pinchToZoom(model),
        transformationInfo = TransformationInfo(sourceRotation = (360 - rotation * 90) % 360),
        alignment = Alignment.Center,
        contentScale = ContentScale.Fit,
    ) {
        onSurfaceSession { live.look.showOn(surface, live.width, live.height) }
    }
}

/** Runs until cancelled, and returns only once nothing draws to [surface] any more. */
private suspend fun LookPreview.showOn(surface: Surface, width: Int, height: Int) {
    addScreen(surface, width, height)
    try {
        awaitCancellation()
    } finally {
        withContext(NonCancellable) {
            suspendCancellableCoroutine { waiting -> removeScreen(surface) { waiting.resume(Unit) } }
        }
    }
}

@Composable
internal fun Modifier.pinchToZoom(model: CameraModel): Modifier {
    val context = LocalContext.current
    val pinch = remember(model, context) { Pinch(model) }
    val detector = remember(pinch) { ZoomGestureDetector(context, listener = pinch) }
    return pointerInput(detector) {
        awaitEachGesture {
            do {
                val event = awaitPointerEvent()
                event.motionEvent?.let(detector::onTouchEvent)
                // A pinch must not end as a tap to focus.
                if (pinch.active) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

private class Pinch(private val model: CameraModel) : ZoomGestureDetector.OnZoomGestureListener {
    var active = false
        private set
    private var ratio = 1f

    override fun onZoomEvent(zoomEvent: ZoomEvent): Boolean {
        val zoom = model.zoom ?: return false
        when (zoomEvent) {
            is ZoomEvent.Begin -> {
                active = true
                ratio = zoom.zoomRatio
            }
            is ZoomEvent.Move -> {
                // Twice the speed of the fingers, as CameraX does.
                val step = (2 * zoomEvent.incrementalScaleFactor - 1).coerceAtLeast(0.01f)
                ratio = (ratio * step).coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
                model.pinchTo(ratio)
            }
            is ZoomEvent.End -> active = false
        }
        return true
    }
}
