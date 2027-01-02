package app.darkloom.camera

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HardwareButtonsTest {
    private val up = KeyEvent.KEYCODE_VOLUME_UP
    private val down = KeyEvent.KEYCODE_VOLUME_DOWN

    @Test fun volumeKeysDoWhatTheUserChose() {
        assertEquals(ButtonAction.SHUTTER, actionOf(up, VolumeKeys.SHUTTER))
        assertEquals(ButtonAction.SHUTTER, actionOf(down, VolumeKeys.SHUTTER))
        assertEquals(ButtonAction.ZOOM_IN, actionOf(up, VolumeKeys.ZOOM))
        assertEquals(ButtonAction.ZOOM_OUT, actionOf(down, VolumeKeys.ZOOM))
        assertNull(actionOf(up, VolumeKeys.VOLUME))
        assertNull(actionOf(down, VolumeKeys.VOLUME))
    }

    @Test fun aCameraButtonAlwaysTakesPhotosAndOtherButtonsAreLeftAlone() {
        for (use in VolumeKeys.entries) {
            assertEquals(ButtonAction.SHUTTER, actionOf(KeyEvent.KEYCODE_CAMERA, use))
            assertNull(actionOf(KeyEvent.KEYCODE_BACK, use))
        }
    }
}
