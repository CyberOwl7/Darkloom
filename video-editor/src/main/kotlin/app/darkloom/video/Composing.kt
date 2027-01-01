package app.darkloom.video

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.SpeedParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import app.darkloom.core.Look
import app.darkloom.engine.LookVideoEffect
import app.darkloom.engine.hlgVideoEffect

/**
 * Turns an edit into what Media3 plays and exports. Both use this one function, so they cannot drift apart.
 *
 * [look] is asked for a clip's look on every frame, which lets a slider change it during the preview.
 * While editing, the screen draws the captions and [MusicPreview] plays the music, so a preview leaves both out.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal fun VideoEdit.toComposition(
    shortSide: Int = minOf(width, height),
    preview: Boolean = false,
    look: (Clip) -> Look = { it.look },
): Composition {
    val scale = minOf(1f, shortSide.toFloat() / minOf(width, height))
    val frame = Presentation.createForWidthAndHeight(even(width * scale), even(height * scale), Presentation.LAYOUT_SCALE_TO_FIT)
    val video = clips.map { clip ->
        item(clip.uri, clip.sourceMs, clip.startMs, clip.endMs)
            // A silent clip still takes its place in the sound, because Media3 fills the gap.
            .setRemoveAudio(clip.volume <= 0f)
            .setSpeed(SpeedParameters(ConstantSpeed(clip.speed), /* shouldMaintainPitch= */ true))
            // Without a limit, a clip at four times the speed would have four times the frames.
            .setFrameRate(MAX_FRAME_RATE)
            // The frame comes last, so that the look leaves the black bars black.
            .setEffects(
                Effects(
                    listOf(volume(clip.volume)),
                    listOfNotNull(if (clip.hlg) hlgVideoEffect() else null, LookVideoEffect { look(clip) }, frame),
                ),
            )
            .build()
    }
    val sequences = buildList {
        add(EditedMediaItemSequence.withAudioAndVideoFrom(video))
        music?.takeUnless { preview }?.let {
            val song = item(it.uri, it.durationMs, 0, it.durationMs)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(volume(it.volume)), emptyList()))
                .build()
            add(EditedMediaItemSequence.withAudioFrom(listOf(song)).buildUpon().setIsLooping(true).build())
        }
    }
    val overlays: List<Effect> =
        if (!preview && captions.isNotEmpty()) listOf(OverlayEffect(listOf(CaptionOverlay(this)))) else emptyList()
    return Composition.Builder(sequences)
        .setEffects(Effects(emptyList(), overlays))
        // Clips can mix HDR and ordinary colour, and captions are ordinary, so the result is always ordinary.
        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        .build()
}

private const val MAX_FRAME_RATE = 60

/** Video encoders need even sizes. */
private fun even(size: Float): Int = (size / 2).toInt().coerceAtLeast(1) * 2

@OptIn(UnstableApi::class)
private fun item(uri: String, lengthMs: Long, startMs: Long, endMs: Long): EditedMediaItem.Builder {
    val media = MediaItem.Builder().setUri(uri).setClippingConfiguration(
        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build(),
    ).build()
    // The length of the whole file, before trimming.
    return EditedMediaItem.Builder(media).setDurationUs(lengthMs * 1000)
}

/** Sets the volume and mixes everything to stereo, so that clips with different sound can be joined. */
@OptIn(UnstableApi::class)
private fun volume(volume: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
    for (channels in 1..6) {
        val matrix =
            if (channels <= 2) ChannelMixingMatrix.createForConstantGain(channels, 2)
            else ChannelMixingMatrix.createForConstantPower(channels, 2)
        putChannelMixingMatrix(matrix.scaleBy(volume))
    }
}

@OptIn(UnstableApi::class)
private class ConstantSpeed(private val speed: Float) : SpeedProvider {
    override fun getSpeed(timeUs: Long) = speed
    override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
}
