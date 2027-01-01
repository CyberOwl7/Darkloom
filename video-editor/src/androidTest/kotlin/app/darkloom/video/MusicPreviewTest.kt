package app.darkloom.video

import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusicPreviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun musicStartsStopsAndRepeatsWithTheVideo() = runBlocking {
        TestMedia(context).use { media ->
            withContext(Dispatchers.Main) {
                var failed = false
                val music = MusicPreview(context) { failed = true }
                try {
                    music.set(media.music().copy(volume = 0.3f))
                    withTimeout(20_000) { while (music.player.playbackState != Player.STATE_READY) delay(20) }
                    // The song lasts one second, so 3.4 s into the video it is at 0.4 s for the fourth time.
                    music.follow(videoPlays = true, videoMs = 3_400)
                    assertEquals(400f, music.player.currentPosition.toFloat(), 60f)
                    assertEquals(0.3f, music.player.volume)
                    assertTrue(music.player.playWhenReady)
                    music.follow(videoPlays = false, videoMs = 3_500)
                    assertFalse(music.player.playWhenReady)
                    music.set(null)
                    music.follow(videoPlays = true, videoMs = 0)
                    assertFalse(music.player.playWhenReady)
                    assertFalse(failed)
                } finally {
                    music.release()
                }
            }
        }
    }
}
