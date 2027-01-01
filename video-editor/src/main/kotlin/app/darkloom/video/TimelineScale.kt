package app.darkloom.video

import kotlin.math.abs

/** Where times fall on the timeline. The playhead stays in the middle and the clips slide under it. */
internal data class TimelineScale(val positionMs: Long, val centre: Float, val pixelsPerMs: Float) {
    fun x(timeMs: Long): Float = centre + (timeMs - positionMs) * pixelsPerMs

    fun time(x: Float): Long = positionMs + ((x - centre) / pixelsPerMs).toLong()
}

/** What a finger can take hold of. */
internal sealed interface Grip {
    val id: Long

    data class Start(override val id: Long) : Grip
    data class End(override val id: Long) : Grip
    data class Body(override val id: Long) : Grip
}

/** Finds what is under a finger at [x], in the clips if [captionRow] is null. Only the [selected] item can be held by its ends, up to [reach] outside it. */
internal fun VideoEdit.gripAt(captionRow: Int?, x: Float, scale: TimelineScale, selected: Long?, reach: Float): Grip? {
    val spans = if (captionRow == null) {
        clips.map { clip -> startOf(clip.id).let { Triple(clip.id, it, it + clip.durationMs) } }
    } else {
        val rows = captionRows()
        captions.filter { rows[it.id] == captionRow }.map { Triple(it.id, it.startMs, it.endMs) }
    }
    spans.firstOrNull { it.first == selected }?.let { (id, start, end) ->
        val toStart = abs(x - scale.x(start))
        val toEnd = abs(x - scale.x(end))
        // Short items have both ends within reach, so the nearer one wins.
        if (minOf(toStart, toEnd) <= reach) return if (toStart < toEnd) Grip.Start(id) else Grip.End(id)
        if (captionRow != null && x in scale.x(start)..scale.x(end)) return Grip.Body(id)
    }
    return spans.firstOrNull { x >= scale.x(it.second) && x < scale.x(it.third) }?.let { Grip.Body(it.first) }
}
