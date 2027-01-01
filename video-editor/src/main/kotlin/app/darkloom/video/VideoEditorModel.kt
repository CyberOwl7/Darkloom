package app.darkloom.video

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import app.darkloom.core.Look
import app.darkloom.engine.PhotoRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Holds one editing session: the edit, its preview player and its export. Use it on the main thread and close it. */
@OptIn(UnstableApi::class, ExperimentalApi::class)
internal class VideoEditorModel(context: Context, private val original: Uri) {
    private val context = context.applicationContext
    private val files = VideoFiles(this.context)
    private val scope: CoroutineScope = MainScope()
    val thumbnails = Thumbnails(files, scope)

    /** Null until the video is read, and if it cannot be. */
    var history by mutableStateOf<History<VideoEdit>?>(null)
        private set
    val edit: VideoEdit? get() = history?.now

    /** The selected clip or caption. */
    var selected by mutableStateOf<Long?>(null)
    var positionMs by mutableLongStateOf(0)
        private set
    var playing by mutableStateOf(false)
        private set

    /** Something the user should know, shown until they dismiss it. */
    var message by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
        private set

    /** 0 to 100 while exporting, otherwise null. */
    var exportProgress by mutableStateOf<Int?>(null)
        private set

    /** The frame at the edge being trimmed, which the player cannot show until the drag ends. */
    var trimFrame by mutableStateOf<Bitmap?>(null)
        private set

    init {
        scope.launch {
            val (saved, fresh) = withContext(Dispatchers.IO) { files.load(original) to files.readVideo(original) }
            val start = saved ?: fresh?.let { VideoEdit(listOf(it.clip.copy(id = 1)), it.width, it.height) }
            if (start == null) {
                failed = true
            } else {
                history = History(start)
                show(start)
            }
        }
    }

    // Changes

    /** See [History.change] for [gesture]. During one, the player waits for [endGesture] unless only looks changed. */
    fun change(new: VideoEdit, gesture: Any? = null) {
        val before = history ?: return
        history = before.change(new, gesture)
        changed(waitForGesture = gesture != null)
    }

    /** Changes how long clips last, and keeps the playhead on the picture the user is looking at. */
    fun changeTiming(new: VideoEdit) {
        val before = edit ?: return
        positionMs = before.samePicture(positionMs, new)
        change(new)
    }

    fun split() {
        val before = edit ?: return
        val new = before.split(positionMs)
        change(new)
        // The playhead is now at the start of the second part, so the tools should act on that one.
        if (selected != null) selected = new.clipAt(positionMs)?.id
    }

    fun endGesture() {
        history = history?.endGesture()
        trimJob?.cancel()
        trimJob = null
        trimFrame = null
        changed()
    }

    fun undo() {
        history = history?.undo()
        changed()
    }

    fun redo() {
        history = history?.redo()
        changed()
    }

    private fun changed(waitForGesture: Boolean = false) {
        val now = edit ?: return
        if (now.clip(selected ?: 0) == null && now.captions.none { it.id == selected }) selected = null
        saveSoon()
        if (!waitForGesture) positionMs = positionMs.coerceIn(0, now.durationMs)
        show(now, waitForGesture)
    }

    fun addVideos(uris: List<Uri>) = scope.launch {
        val read = withContext(Dispatchers.IO) {
            uris.onEach(files::keepAccess).mapNotNull { files.readVideo(it)?.clip }
        }
        val now = edit ?: return@launch
        if (read.size < uris.size) message = "Some videos could not be read on this phone, so they were left out."
        if (read.isNotEmpty()) change(now.add(read, afterId = now.clipAt(positionMs)?.id))
    }

    fun setMusic(uri: Uri) = scope.launch {
        val music = withContext(Dispatchers.IO) {
            files.keepAccess(uri)
            files.readMusic(uri)
        }
        val now = edit ?: return@launch
        if (music == null) message = "That file has no sound this phone can play." else change(now.copy(music = music))
    }

    // Preview

    /** Read by the video thread on every frame, so that sliders act at once. */
    @Volatile private var looks: Map<Long, Look> = emptyMap()
    private var shown: VideoEdit? = null
    private var scrubbing = false
    private var closed = false

    private val music = MusicPreview(this.context) { message = "The music cannot be played in the preview." }

    private val player = CompositionPlayer.Builder(this.context)
        .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus= */ true)
        // Lets a paused frame be drawn again when its look changes.
        .experimentalSetEnableReplayableCache(true)
        .build()
        .apply {
            addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    playing = playWhenReady
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) = music.follow(isPlaying, currentPosition)

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        pause()
                        edit?.let { positionMs = it.durationMs }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    pause()
                    shown = null
                    message = "The preview stopped: ${error.errorCodeName}. Your edit is saved."
                }
            })
        }

    /**
     * The player draws at one size and Android scales it to the view. Otherwise a paused picture would be drawn in
     * the wrong place after the view changes size, because the player draws nothing new until it plays.
     */
    fun attach(view: SurfaceView) {
        edit?.let {
            val scale = minOf(1f, PREVIEW_SHORT_SIDE.toFloat() / minOf(it.width, it.height))
            view.holder.setFixedSize((it.width * scale).roundToInt(), (it.height * scale).roundToInt())
        }
        player.setVideoSurfaceView(view)
    }

    fun detach(view: SurfaceView) = player.clearVideoSurfaceView(view)

    /** Rebuilds the player only if something changed that it cannot pick up while running. */
    private fun show(edit: VideoEdit, waitForGesture: Boolean = false) {
        val newLooks = edit.clips.associate { it.id to it.look }
        val looksChanged = newLooks != looks
        looks = newLooks
        if (exportProgress != null || closed) return
        music.set(edit.music)
        val needed = edit.copy(clips = edit.clips.map { it.copy(look = Look.NEUTRAL) }, captions = emptyList(), music = null)
        if (needed == shown) {
            if (looksChanged && !player.isPlaying) player.experimentalRedrawLastFrame()
        } else if (!waitForGesture) {
            shown = needed
            val composition = edit.toComposition(PREVIEW_SHORT_SIDE, preview = true) { looks[it.id] ?: it.look }
            player.setComposition(composition, playerTime(positionMs, edit))
            player.prepare()
        }
    }

    /** The very end has no frame to show. */
    private fun playerTime(timeMs: Long, edit: VideoEdit) = timeMs.coerceIn(0, (edit.durationMs - 1).coerceAtLeast(0))

    fun playOrPause() {
        val edit = edit ?: return
        if (player.playWhenReady) {
            player.pause()
        } else {
            show(edit)
            if (positionMs >= edit.durationMs - 50) seek(0) else seek(edit.safeStart(positionMs))
            player.play()
        }
    }

    fun pause() = player.pause()

    /** Call on every drawn frame while playing. */
    fun followPlayer() {
        if (!player.isPlaying || scrubbing) return
        positionMs = player.currentPosition
        music.follow(videoPlays = true, positionMs)
    }

    fun startScrubbing() {
        if (scrubbing) return
        scrubbing = true
        player.pause()
        player.isScrubbingModeEnabled = true
    }

    fun seek(timeMs: Long) {
        val edit = edit ?: return
        positionMs = timeMs.coerceIn(0, edit.durationMs)
        val target = playerTime(positionMs, edit)
        // Seeking to where the player already is would silence it (androidx/media issue 3482).
        if (target != player.currentPosition) player.seekTo(target)
    }

    fun stopScrubbing() {
        if (!scrubbing) return
        scrubbing = false
        player.isScrubbingModeEnabled = false
        seek(positionMs)
    }

    /** A small picture of how [clip] starts, without its look. Call it from a background thread. */
    fun frame(clip: Clip): Bitmap? = files.frame(clip.uri, clip.startMs, SAMPLE_PIXELS, exact = false)

    private var trimJob: Job? = null
    private var trimWanted: Pair<Clip, Long>? = null

    /**
     * Trims while a finger drags an edge. [timelineMs] moves the timeline along, and may leave the video
     * until the finger lifts.
     */
    fun trimTo(new: VideoEdit, clipId: Long, atStart: Boolean, timelineMs: Long) {
        player.pause()
        change(new, gesture = "trim $clipId $atStart")
        positionMs = timelineMs
        val clip = new.clip(clipId) ?: return
        trimWanted = clip to if (atStart) clip.startMs else (clip.endMs - 1).coerceAtLeast(0)
        if (trimJob?.isActive == true) return
        // Finding a frame is slower than a finger, so only the newest place is looked up each time.
        trimJob = scope.launch {
            while (true) {
                val (wanted, time) = trimWanted ?: break
                trimWanted = null
                val frame = withContext(Dispatchers.IO) {
                    files.frame(wanted.uri, time, TRIM_FRAME_PIXELS, exact = true)?.let {
                        if (wanted.look == Look.NEUTRAL) it else PhotoRenderer().render(it, wanted.look)
                    }
                }
                if (frame != null) trimFrame = frame
            }
        }
    }

    // Saving

    private var saveJob: Job? = null

    private fun saveSoon() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(500)
            saveNow()
        }
    }

    /** The file is a few kilobytes, so writing it here cannot be felt. */
    fun saveNow() {
        saveJob?.cancel()
        saveJob = null
        val history = history ?: return
        try {
            files.save(original, history.now)
        } catch (e: java.io.IOException) {
            message = "Your edit could not be saved: ${e.message}"
        }
    }

    private var exportJob: Job? = null

    fun export() {
        val edit = edit ?: return
        if (exportProgress != null) return
        exportProgress = 0
        saveNow()
        // Phones have few video decoders, and the export needs them.
        player.stop()
        shown = null
        exportJob = scope.launch {
            message = try {
                val saved = Exporter.export(context, edit) { exportProgress = it }
                "Saved a copy in Movies/Darkloom. The original is unchanged." +
                    if (saved.smaller) " This phone could not save it at full size, so the copy is smaller." else ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "The video could not be saved: ${e.message}"
            } finally {
                exportProgress = null
                this@VideoEditorModel.edit?.let(::show)
            }
        }
    }

    fun cancelExport() = exportJob?.cancel()

    fun close() {
        saveNow()
        closed = true
        scope.cancel()
        player.release()
        music.release()
    }

    private companion object {
        const val PREVIEW_SHORT_SIDE = 1080
        const val TRIM_FRAME_PIXELS = 960
        const val SAMPLE_PIXELS = 320
    }
}
