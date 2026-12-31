package app.darkloom.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.core.Look
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PathCheckTest {
    private val check = PathCheck(InstrumentationRegistry.getInstrumentation().targetContext)

    @Test fun photoMatchesReference() = expect("photo", check.photo(Look.TEST), PathCheck.PHOTO_LIMIT)

    @Test fun cameraMatchesReference() = expect("camera", check.camera(Look.TEST), PathCheck.CAMERA_LIMIT)

    @Test fun videoMatchesReference() = expect("video", check.video(Look.TEST), PathCheck.VIDEO_LIMIT)

    /** Shows how much of the video error comes from the encoder rather than the look. */
    @Test fun unchangedVideoMatchesReference() =
        expect("video, neutral look", check.video(Look.NEUTRAL), PathCheck.VIDEO_LIMIT)

    @Test fun ultraHdrPhotoKeepsItsGainMap() {
        val photo = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        photo.eraseColor(Color.GRAY)
        photo.gainmap = Gainmap(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        assertNotNull(PhotoRenderer().render(photo, Look.TEST).gainmap)
    }

    private fun expect(path: String, error: Int, limit: Int) {
        Log.i("PathCheck", "$path: worst error $error/255, limit $limit")
        assertTrue("$path: worst error $error/255, limit $limit", error <= limit)
    }
}
