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
    private var correctedAt = 0L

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
        val wanted = videoMs % length
        val apart = abs(player.currentPosition - wanted).let { minOf(it, length - it) }
        val now = SystemClock.elapsedRealtime()
        // A correction can be heard, so small differences stay and large ones are not corrected again at once.
        if (!player.playWhenReady || (apart > 100 && now - correctedAt > 1_000)) {
            if (apart > 20) player.seekTo(wanted)
            correctedAt = now
        }
        player.play()
    }

    fun release() = player.release()
}
