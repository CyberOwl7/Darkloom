package app.darkloom.video

import app.darkloom.core.Look
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Everything the user did to a video, stored as settings and never as pixels. Preview and export are both
 * built from this. Unless a name says "source", times are milliseconds on the finished video's timeline.
 */
@Serializable
data class VideoEdit(
    val clips: List<Clip>,
    /** Size of the finished video. Clips of another shape get black bars. */
    val width: Int,
    val height: Int,
    val captions: List<Caption> = emptyList(),
    val music: Music? = null,
) {
    val durationMs: Long get() = clips.sumOf { it.durationMs }

    fun startOf(clipId: Long): Long = clips.takeWhile { it.id != clipId }.sumOf { it.durationMs }

    /** The clip showing at [timeMs]. The end of the video belongs to the last clip. */
    fun clipAt(timeMs: Long): Clip? {
        var end = 0L
        return clips.firstOrNull {
            end += it.durationMs
            timeMs < end
        } ?: clips.lastOrNull()
    }

    fun clip(id: Long): Clip? = clips.firstOrNull { it.id == id }

    /** The moment of the original file that shows at [timeMs]. */
    fun sourceTimeAt(timeMs: Long): Long? =
        clipAt(timeMs)?.let { it.toSource(timeMs - startOf(it.id)) }

    /** Where the picture at [timeMs] is after the change to [new], so the playhead can stay on it. */
    fun samePicture(timeMs: Long, new: VideoEdit): Long {
        val clip = clipAt(timeMs)?.let { new.clip(it.id) } ?: return timeMs
        val source = checkNotNull(sourceTimeAt(timeMs)).coerceIn(clip.startMs, clip.endMs)
        return new.startOf(clip.id) + clip.toTimeline(source)
    }

    /**
     * Where to start playing from [timeMs]. Media3 1.11 can freeze if it starts just before the next clip
     * (androidx/media issue 3452), so this skips those last few frames.
     */
    fun safeStart(timeMs: Long): Long {
        val clip = clipAt(timeMs) ?: return timeMs
        val end = startOf(clip.id) + clip.durationMs
        return if (clip.id != clips.last().id && (end - timeMs) * clip.speed < 80) end else timeMs
    }

    // Clips. Captions stay with the picture they were placed on when clips before them change.

    fun change(id: Long, change: (Clip) -> Clip): VideoEdit =
        withClips(clips.map { if (it.id == id) change(it) else it })

    /** Moves the start of a clip to [sourceMs], keeping it inside the file and the clip long enough to see. */
    fun trimStart(id: Long, sourceMs: Long) = change(id) {
        it.copy(startMs = sourceMs.coerceIn(0, (it.endMs - it.shortest).coerceAtLeast(0)))
    }

    fun trimEnd(id: Long, sourceMs: Long) = change(id) {
        it.copy(endMs = sourceMs.coerceIn((it.startMs + it.shortest).coerceAtMost(it.sourceMs), it.sourceMs))
    }

    fun canSplit(timeMs: Long): Boolean {
        val clip = clipAt(timeMs) ?: return false
        val source = clip.toSource(timeMs - startOf(clip.id))
        return source - clip.startMs >= clip.shortest && clip.endMs - source >= clip.shortest
    }

    fun split(timeMs: Long): VideoEdit {
        if (!canSplit(timeMs)) return this
        val clip = checkNotNull(clipAt(timeMs))
        val source = clip.toSource(timeMs - startOf(clip.id))
        // Nothing moves on the timeline, so the captions need no change.
        return copy(
            clips = clips.flatMap {
                if (it.id != clip.id) listOf(it) else listOf(it.copy(endMs = source), it.copy(id = nextId(), startMs = source))
            },
        )
    }

    /** Joins [added] on after the clip [afterId], or at the end. */
    fun add(added: List<Clip>, afterId: Long? = null): VideoEdit {
        val first = nextId()
        val at = clips.indexOfFirst { it.id == afterId }.let { if (it < 0) clips.size else it + 1 }
        val new = added.mapIndexed { i, clip -> clip.copy(id = first + i) }
        return withClips(clips.take(at) + new + clips.drop(at))
    }

    /** The last clip cannot be removed, because a video needs one. */
    fun remove(id: Long): VideoEdit = if (clips.size < 2) this else withClips(clips.filter { it.id != id })

    fun move(id: Long, by: Int): VideoEdit {
        val from = clips.indexOfFirst { it.id == id }
        val to = from + by
        if (from < 0 || to !in clips.indices) return this
        return withClips(clips.toMutableList().apply { add(to, removeAt(from)) })
    }

    private fun withClips(new: List<Clip>): VideoEdit {
        val changed = copy(clips = new)
        val total = changed.durationMs
        return changed.copy(
            captions = captions.mapNotNull { caption ->
                val old = clipAt(caption.startMs) ?: return@mapNotNull null
                val now = changed.clip(old.id) ?: return@mapNotNull null
                val source = old.toSource(caption.startMs - startOf(old.id))
                val start = changed.startOf(now.id) + now.toTimeline(source.coerceIn(now.startMs, now.endMs))
                caption.placed(start, start + caption.endMs - caption.startMs, total)
            },
        )
    }

    // Captions and stickers

    fun addCaption(caption: Caption, atMs: Long): VideoEdit {
        val new = caption.copy(id = nextId()).placed(atMs, atMs + Caption.USUAL_MS, durationMs)
        // Moves up past captions already in that place, so that two new ones can both be read.
        val taken = captions.filter { it.startMs < new.endMs && new.startMs < it.endMs && it.x == new.x }.map { it.y }
        val free = generateSequence(new.y) { it - 0.15f }.takeWhile { it > 0.1f }
            .firstOrNull { y -> taken.none { abs(it - y) < 0.1f } }
        return copy(captions = captions + new.copy(y = free ?: new.y))
    }

    fun changeCaption(id: Long, change: (Caption) -> Caption): VideoEdit = copy(
        captions = captions.map {
            if (it.id != id) it else change(it).let { new -> new.placed(new.startMs, new.endMs, durationMs) }
        },
    )

    fun removeCaption(id: Long): VideoEdit = copy(captions = captions.filter { it.id != id })

    /** Later captions are drawn on top. */
    fun captionsAt(timeMs: Long): List<Caption> =
        // The last frame shows at the very end, where every caption would otherwise be over.
        timeMs.coerceAtMost(durationMs - 1).let { at -> captions.filter { at >= it.startMs && at < it.endMs } }

    /** Which of the timeline's caption rows each caption is in, so that those showing together do not hide each other. */
    fun captionRows(): Map<Long, Int> {
        val ends = ArrayList<Long>()
        return captions.sortedWith(compareBy(Caption::startMs, Caption::id)).associate { caption ->
            val free = ends.indexOfFirst { it <= caption.startMs }
            val row = if (free >= 0) free else ends.size.also { ends.add(0) }
            ends[row] = caption.endMs
            caption.id to row
        }
    }

    /** Clips and captions share one set of ids, so the screen can hold one selected id. */
    fun nextId(): Long = maxOf(clips.maxOfOrNull { it.id } ?: 0, captions.maxOfOrNull { it.id } ?: 0) + 1
}

/** Part of one video file. */
@Serializable
data class Clip(
    val uri: String,
    /** Length of the whole file. */
    val sourceMs: Long,
    val startMs: Long = 0,
    val endMs: Long = sourceMs,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val look: Look = Look.NEUTRAL,
    /** An HLG video, the kind of HDR most phones record. It needs its brightness put right. */
    val hlg: Boolean = false,
    val id: Long = 0,
) {
    /** How long the clip lasts in the finished video. */
    val durationMs: Long get() = toTimeline(endMs)

    /** The shortest piece of the file that still shows for [MIN_MS]. */
    internal val shortest: Long get() = (MIN_MS * speed).roundToLong()

    internal fun toTimeline(source: Long): Long = ((source - startMs) / speed.toDouble()).roundToLong()

    internal fun toSource(sinceStart: Long): Long =
        (startMs + (sinceStart * speed.toDouble()).roundToLong()).coerceIn(startMs, endMs)

    companion object {
        const val MIN_MS = 100L
        val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 4f)
    }
}

/** Text or an emoji sticker on top of the video. */
@Serializable
data class Caption(
    val text: String,
    val startMs: Long = 0,
    val endMs: Long = 0,
    /** Centre, as a fraction of the frame. */
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    /** Height of a letter, as a fraction of the frame's shorter side. */
    val size: Float = 0.09f,
    val degrees: Float = 0f,
    val colour: Int = 0xFFFFFFFF.toInt(),
    /** A dark box behind the text, for reading it over a busy picture. */
    val box: Boolean = false,
    val sticker: Boolean = false,
    val id: Long = 0,
) {
    /** Keeps the caption inside a video of [totalMs], and long enough to see. */
    internal fun placed(start: Long, end: Long, totalMs: Long): Caption {
        val from = start.coerceIn(0, (totalMs - Clip.MIN_MS).coerceAtLeast(0))
        return copy(
            startMs = from,
            endMs = end.coerceIn(from + Clip.MIN_MS, maxOf(totalMs, from + Clip.MIN_MS)),
            x = x.coerceIn(0f, 1f),
            y = y.coerceIn(0f, 1f),
            size = size.coerceIn(0.03f, 0.6f),
        )
    }

    companion object {
        const val USUAL_MS = 3_000L
    }
}

/** Plays from the start of the video, and repeats if it is shorter. */
@Serializable
data class Music(val uri: String, val name: String, val durationMs: Long, val volume: Float = 0.5f)
