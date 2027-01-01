package app.darkloom.video

import app.darkloom.core.Look
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEditTest {
    private val edit = VideoEdit(
        clips = listOf(Clip("a", 10_000, id = 1), Clip("b", 6_000, startMs = 1_000, endMs = 5_000, speed = 2f, id = 2)),
        width = 1920,
        height = 1080,
    )

    @Test fun speedShortensAClip() {
        assertEquals(12_000, edit.durationMs)
        assertEquals(10_000, edit.startOf(2))
        assertEquals(3_000L, edit.sourceTimeAt(11_000))
    }

    @Test fun theEndBelongsToTheLastClip() {
        assertEquals(1L, edit.clipAt(9_999)?.id)
        assertEquals(2L, edit.clipAt(10_000)?.id)
        assertEquals(2L, edit.clipAt(12_000)?.id)
    }

    @Test fun splittingKeepsEveryMoment() {
        val split = edit.split(11_000)
        assertEquals(listOf(0L to 10_000L, 1_000L to 3_000L, 3_000L to 5_000L), split.clips.map { it.startMs to it.endMs })
        assertEquals(3, split.clips.map { it.id }.toSet().size)
        for (time in 0..12_000L step 250) assertEquals(edit.sourceTimeAt(time), split.sourceTimeAt(time))
    }

    @Test fun aSplitTooCloseToAnEdgeDoesNothing() {
        assertFalse(edit.canSplit(10_050))
        assertSame(edit, edit.split(10_050))
        assertTrue(edit.canSplit(10_100))
    }

    @Test fun trimmingStaysInsideTheFile() {
        assertEquals(0L, edit.trimStart(2, -500).clip(2)?.startMs)
        assertEquals(6_000L, edit.trimEnd(2, 99_000).clip(2)?.endMs)
        // At double speed the shortest clip needs twice as much of the file.
        assertEquals(4_800L, edit.trimStart(2, 5_000).clip(2)?.startMs)
        assertEquals(1_200L, edit.trimEnd(2, 0).clip(2)?.endMs)
    }

    @Test fun aFileShorterThanTheMinimumCanStillBeTrimmed() {
        val tiny = edit.copy(clips = listOf(Clip("c", 40, id = 1)))
        assertEquals(tiny, tiny.trimStart(1, 20))
        assertEquals(tiny, tiny.trimEnd(1, 20))
    }

    @Test fun clipsMoveAndTheLastOneStays() {
        assertEquals(listOf(2L, 1L), edit.move(1, 1).clips.map { it.id })
        assertSame(edit, edit.move(1, -1))
        val one = edit.remove(1)
        assertEquals(listOf(2L), one.clips.map { it.id })
        assertSame(one, one.remove(2))
    }

    @Test fun addedClipsGetNewIds() {
        val more = edit.add(listOf(Clip("c", 1_000), Clip("d", 1_000)), afterId = 1)
        assertEquals(listOf("a", "c", "d", "b"), more.clips.map { it.uri })
        assertEquals(4, more.clips.map { it.id }.toSet().size)
    }

    @Test fun captionsFollowTheirPicture() {
        val captioned = edit.addCaption(Caption("hi"), 10_500)
        val source = captioned.sourceTimeAt(10_500)
        fun check(changed: VideoEdit) =
            assertEquals(source, changed.sourceTimeAt(changed.captions.single().startMs))
        check(captioned.trimStart(1, 4_000))
        check(captioned.move(2, -1))
        check(captioned.change(2) { it.copy(speed = 0.5f) })
        check(captioned.add(listOf(Clip("c", 1_000)), afterId = 1))
        assertTrue(captioned.remove(2).captions.isEmpty())
    }

    @Test fun captionsStayInsideTheVideo() {
        val late = edit.addCaption(Caption("hi"), 12_000).captions.single()
        assertEquals(11_900L to 12_000L, late.startMs to late.endMs)
        val captioned = edit.addCaption(Caption("hi"), 11_000)
        assertEquals(1, captioned.captionsAt(12_000).size)
        assertEquals(0, captioned.captionsAt(10_999).size)
        assertEquals(1f, captioned.changeCaption(3) { it.copy(x = 4f) }.captions.single().x)
    }

    @Test fun captionsThatShowTogetherGetTheirOwnRows() {
        val captioned = edit.addCaption(Caption("a"), 0).addCaption(Caption("b"), 1_000).addCaption(Caption("c"), 3_000)
        assertEquals(mapOf(3L to 0, 4L to 1, 5L to 0), captioned.captionRows())
    }

    @Test fun newCaptionsDoNotCoverEachOther() {
        val two = edit.addCaption(Caption("a", y = 0.8f), 0).addCaption(Caption("b", y = 0.8f), 1_000)
        assertEquals(listOf(0.8f, 0.8f - 0.15f), two.captions.map { it.y })
        // A caption at another time leaves the place free.
        assertEquals(0.8f, two.addCaption(Caption("c", y = 0.8f), 8_000).captions.last().y)
    }

    @Test fun thePlayheadCanStayOnItsPicture() {
        val slower = edit.change(1) { it.copy(speed = 0.5f) }
        assertEquals(8_000, edit.samePicture(4_000, slower))
        assertEquals(21_000, edit.samePicture(11_000, slower))
        assertEquals(5_000, edit.samePicture(3_000, edit.move(1, 1)))
    }

    @Test fun playingStartsClearOfTheNextClip() {
        assertEquals(10_000, edit.safeStart(9_950))
        assertEquals(9_900, edit.safeStart(9_900))
        assertEquals(11_990, edit.safeStart(11_990))
    }

    @Test fun savedEditsOpenUnchanged() {
        val full = edit.addCaption(Caption("Ha ✨", box = true), 0)
            .copy(music = Music("m", "Song", 5_000))
            .change(1) { it.copy(look = Look.TEST) }
        assertEquals(full, Json.decodeFromString<VideoEdit>(Json.encodeToString(full)))
    }
}
