package app.darkloom.video

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Counts the frames the preview drops, with and without music. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
@RunWith(AndroidJUnit4::class)
class PreviewSpeedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val media = TestMedia(context)

    @After fun cleanUp() = media.close()

    @Test fun findWhatMusicSlowsDown() {
        val silent = media.edit(media.source(1280, 720, *IntArray(6) { 0xFF802020.toInt() + it * 0x1010 }))
        val edit = silent.copy(music = media.music())
        val full = edit.toComposition(withCaptions = false)
        fun withMusic(change: (EditedMediaItemSequence) -> EditedMediaItemSequence) =
            Composition.Builder(full.sequences[0], change(full.sequences[1])).setHdrMode(full.hdrMode).build()
        val results = linkedMapOf<String, Int>()
        fun measure(name: String, composition: Composition, setUp: CompositionPlayer.Builder.() -> Unit = {}) {
            results[name] = dropped(composition, setUp)
            Log.i("ExportTest", "dropped frames, $name: ${results[name]}")
        }
        measure("no music", silent.toComposition(withCaptions = false))
        measure("music", full)
        measure("music, not looping", withMusic { it.buildUpon().setIsLooping(false).build() })
        measure("music, no volume change", withMusic { song ->
            val item = song.editedMediaItems[0].buildUpon().setEffects(Effects.EMPTY).build()
            EditedMediaItemSequence.withAudioFrom(listOf(item)).buildUpon().setIsLooping(true).build()
        })
        measure("music, each stream on its own", full) { setPerStreamMediaProgressionEnabled(true) }
        measure("music, late frames kept", full) { experimentalSetLateThresholdToDropInputUs(C.TIME_UNSET) }
        measure("music, no replay cache", full) { experimentalSetEnableReplayableCache(false) }
        assertTrue("$results", results.getValue("music") <= results.getValue("no music") + 15)
    }

    private fun dropped(composition: Composition, setUp: CompositionPlayer.Builder.() -> Unit): Int {
        val ended = CountDownLatch(1)
        var failure: PlaybackException? = null
        var count = 0
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(1280, 720) }
        val surface = Surface(texture)
        lateinit var player: CompositionPlayer
        onMain {
            player = CompositionPlayer.Builder(context).experimentalSetEnableReplayableCache(true).apply(setUp).build()
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onDroppedVideoFrames(time: AnalyticsListener.EventTime, frames: Int, elapsedMs: Long) {
                    count += frames
                }
            })
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) ended.countDown()
                }

                override fun onPlayerError(error: PlaybackException) {
                    failure = error
                    ended.countDown()
                }
            })
            player.setVideoSurface(surface, Size(1280, 720))
            player.setComposition(composition)
            player.prepare()
            player.play()
        }
        val finished = ended.await(40, TimeUnit.SECONDS)
        onMain { player.release() }
        surface.release()
        texture.release()
        failure?.let { throw it }
        check(finished) { "The preview did not reach the end" }
        return count
    }

    private fun onMain(block: () -> Unit) = runBlocking { withContext(Dispatchers.Main) { block() } }
}
