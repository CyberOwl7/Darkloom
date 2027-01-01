package app.darkloom.video

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.PlaybackParameters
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

    /** Catching up must not be done by jumping, because every jump leaves a gap in the sound. */
    @Test fun musicKeepsPaceWithoutJumping() = runBlocking {
        TestMedia(context).use { media ->
            withContext(Dispatchers.Main) {
                val music = MusicPreview(context) { error("The music failed") }
                try {
                    music.set(media.music())
                    withTimeout(20_000) { while (music.player.playbackState != Player.STATE_READY) delay(20) }
                    var jumps = 0
                    var speeds = 0
                    music.player.addListener(object : Player.Listener {
                        override fun onPositionDiscontinuity(
                            old: Player.PositionInfo, new: Player.PositionInfo, reason: Int,
                        ) {
                            if (reason == Player.DISCONTINUITY_REASON_SEEK) jumps++
                        }

                        override fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
                            speeds++
                        }
                    })
                    val start = SystemClock.elapsedRealtime()
                    val behinds = mutableListOf<Long>()
                    while (true) {
                        val video = SystemClock.elapsedRealtime() - start
                        if (video > 8_000) break
                        music.follow(videoPlays = true, video)
                        // The song lasts one second and repeats.
                        val behind = (video - music.player.currentPosition).mod(1_000L)
                        if (video > 5_000) behinds += if (behind > 500) behind - 1_000 else behind
                        delay(16)
                    }
                    // An emulator without sound reports the music's place in steps of 250 ms, so only the average counts.
                    val average = behinds.average()
                    Log.i("ExportTest", "music behind the video: $average ms, from ${behinds.min()} to ${behinds.max()}, $speeds speed changes")
                    assertEquals("only the start may jump", 1, jumps)
                    assertEquals(0.0, average, 60.0)
                } finally {
                    music.release()
                }
            }
        }
    }
}
