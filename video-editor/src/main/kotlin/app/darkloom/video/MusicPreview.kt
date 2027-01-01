package app.darkloom.video

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs

/**
 * Plays the music under the preview with a player of its own. Inside Media3's CompositionPlayer, a second
 * sequence made a Pixel 10 Pro drop half the video's frames, and without one it dropped none (Media3 1.11.2).
 * The export mixes the music itself and has no such problem. Use it on the main thread.
 */
@OptIn(UnstableApi::class)
internal class MusicPreview(context: Context, onError: () -> Unit) {
    private var uri: String? = null
    private var startedAt = 0L

    /** How long the music takes to start on this phone, measured again after every start. */
    private var startDelay = 0L
    private var measured = false

    /** How far the music is behind, in ms, averaged because some devices report its place in large steps. */
    private var averageBehind: Float? = null
    private var averagedAt = 0L

    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setUsePlatformDiagnostics(false)
        // The video's player asks for the sound of other apps to stop. Asking twice would stop the video.
        .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ false)
        .build()
        .apply {
            repeatMode = Player.REPEAT_MODE_ONE
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = onError()
            })
        }

    fun set(music: Music?) {
        player.volume = music?.volume ?: 0f
        if (music?.uri == uri) return
        uri = music?.uri
        if (music == null) {
            player.stop()
            player.clearMediaItems()
        } else {
            player.setMediaItem(MediaItem.fromUri(music.uri))
            player.prepare()
        }
    }

    /** Keeps the music at the video's place. Call it when the video starts or stops, and while it plays. */
    fun follow(videoPlays: Boolean, videoMs: Long) {
        if (!videoPlays || uri == null) {
            player.pause()
            return
        }
        val length = player.duration
        if (length == C.TIME_UNSET || length <= 0) return
        if (!player.playWhenReady) return start(videoMs, length)
        // Its place means nothing until the sound really runs.
        val now = SystemClock.elapsedRealtime()
        if (!player.isPlaying || now - startedAt < 300) return
        val latest = behind(videoMs, length)
        val before = averageBehind ?: latest.toFloat()
        val behind = before + (latest - before) * ((now - averagedAt) / 400f).coerceAtMost(1f)
        averageBehind = behind
        averagedAt = now
        if (now - startedAt < 1_000) return
        if (abs(behind) > 500) return start(videoMs, length)
        if (!measured) startDelay = (startDelay + behind.toLong()).coerceIn(0, 400)
        measured = true
        keepPace(behind)
    }

    /** How far the music is behind the video, or ahead of it if negative, when it repeats every [length] ms. */
    private fun behind(videoMs: Long, length: Long): Long {
        val apart = (videoMs - player.currentPosition).mod(length)
        return if (apart > length / 2) apart - length else apart
    }

    /** The video does not wait for the music, so the music starts as far ahead as it was late last time. */
    private fun start(videoMs: Long, length: Long) {
        player.setPlaybackSpeed(1f)
        player.seekTo((videoMs + startDelay) % length)
        player.play()
        startedAt = SystemClock.elapsedRealtime()
        measured = false
        averageBehind = null
    }

    /** Catches up by playing slightly faster or slower at the same pitch. A jump would be heard as a gap. */
    private fun keepPace(behind: Float) {
        val speed = player.playbackParameters.speed
        val wanted = when {
            behind > 40 -> 1.05f
            behind < -40 -> 0.95f
            // Once begun, go on until nearly level, or the speed would keep switching.
            speed > 1 && behind > 15 || speed < 1 && behind < -15 -> speed
            else -> 1f
        }
        if (wanted != speed) player.setPlaybackSpeed(wanted)
    }

    fun release() = player.release()
}
