package app.darkloom.camera

import android.view.KeyEvent
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView

/** What the volume keys do in the camera. Bluetooth shutter buttons press them too. */
enum class VolumeKeys(internal val label: String) { SHUTTER("Shutter"), ZOOM("Zoom"), VOLUME("Volume") }

internal enum class ButtonAction { SHUTTER, ZOOM_IN, ZOOM_OUT }

/** Returns null for a button that is left to Android. */
internal fun actionOf(keyCode: Int, volumeKeys: VolumeKeys): ButtonAction? = when (keyCode) {
    KeyEvent.KEYCODE_CAMERA -> ButtonAction.SHUTTER
    KeyEvent.KEYCODE_ZOOM_IN -> ButtonAction.ZOOM_IN
    KeyEvent.KEYCODE_ZOOM_OUT -> ButtonAction.ZOOM_OUT
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> when (volumeKeys) {
        VolumeKeys.SHUTTER -> ButtonAction.SHUTTER
        VolumeKeys.ZOOM -> if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) ButtonAction.ZOOM_IN else ButtonAction.ZOOM_OUT
        VolumeKeys.VOLUME -> null
    }
    else -> null
}

/** Follows the phone's buttons while it is on the screen. `held` is true for the repeats of a button kept down. */
@Composable
internal fun HardwareButtons(volumeKeys: VolumeKeys, onPress: (action: ButtonAction, held: Boolean) -> Unit) {
    val view = LocalView.current
    val keys by rememberUpdatedState(volumeKeys)
    val press by rememberUpdatedState(onPress)
    DisposableEffect(view) {
        // Compose's own key events need something on the screen to have the focus, which a camera seldom has.
        val listener = View.OnUnhandledKeyEventListener { _, event ->
            val action = actionOf(event.keyCode, keys)
            if (action != null && event.action == KeyEvent.ACTION_DOWN) press(action, event.repeatCount > 0)
            action != null
        }
        view.addOnUnhandledKeyEventListener(listener)
        onDispose { view.removeOnUnhandledKeyEventListener(listener) }
    }
}
