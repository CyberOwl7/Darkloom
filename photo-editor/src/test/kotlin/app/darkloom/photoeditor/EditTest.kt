package app.darkloom.photoeditor

import app.darkloom.core.Framing
import app.darkloom.core.Look
import app.darkloom.core.RawSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditTest {
    private val a = Edit(Look(exposure = 0.5f))
    private val b = Edit(Look(exposure = 1f))

    @Test fun anEditSurvivesSaving() {
        val edit = Edit(
            Look.TEST,
            Framing(turns = 3, flip = true, angle = 4f, right = 0.5f),
            listOf(Stroke(-1, 0.01f, listOf(0f, 0.5f), true), Label(-1, 0.1f, "Hi\n“you”", 0.5f, 0.5f, 30f)),
        )
        assertEquals(edit, Json.decodeFromString<Edit>(Json.encodeToString(edit)))
        assertEquals(Edit(), Json.decodeFromString<Edit>("{}"))
    }

    @Test fun aDragIsOneUndoStep() {
        val history = History(Edit())
        for (i in 1..5) history.drag(Edit(Look(exposure = i / 10f)))
        history.settle()
        history.settle()
        assertEquals(a, history.current)
        history.undo()
        assertEquals(Edit(), history.current)
        assertFalse(history.canUndo)
        history.redo()
        assertEquals(a, history.current)
    }

    @Test fun aNewChangeEndsRedo() {
        val history = History(Edit())
        history.change(a)
        history.undo()
        assertTrue(history.canRedo)
        history.change(b)
        assertFalse(history.canRedo)
        history.redo()
        assertEquals(b, history.current)
    }

    @Test fun placesMapToTheCanvasAndBack() {
        val framing = Framing(turns = 1, flip = true, angle = 10f, left = 0.2f)
        val place = Placement(framing.placement(400, 300, 0.5f), 400, 300)
        val x = place.x(0.3f, 0.6f)
        val y = place.y(0.3f, 0.6f)
        assertEquals(0.3f, place.photoX(x, y), 1e-4f)
        assertEquals(0.6f, place.photoY(x, y), 1e-4f)
        assertEquals(200f, place.unit, 0.01f)
    }

    @Test fun newWordsStandUprightOnAnyFraming() {
        for (turns in 0..3) for (flip in listOf(false, true)) {
            val place = Placement(Framing(turns, flip, 12f).placement(400, 300), 400, 300)
            assertEquals(0f, place.canvasAngle(place.uprightAngle()), 0.01f)
        }
    }

    @Test fun wordsTurnWithThePhotoButStayReadableWhenMirrored() {
        val turned = Placement(Framing(turns = 1).placement(400, 300), 400, 300)
        assertEquals(90f, turned.canvasAngle(0f), 0.01f)
        val mirrored = Placement(Framing(flip = true).placement(400, 300), 400, 300)
        assertEquals(0f, mirrored.canvasAngle(0f), 0.01f)
    }

    @Test fun timeZoneComesFromTheExactMoment() {
        val taken = 1_748_773_800_000 // 2025-06-01 10:30:00 UTC
        assertEquals("+02:00", timeZone("2025:06:01 12:30:00", taken + 250))
        assertEquals("-03:30", timeZone("2025:06:01 07:00:00", taken))
        assertEquals("+00:00", timeZone("2025:06:01 10:30:00", taken))
        assertNull(timeZone("2025:06:01 10:31:00", taken))
        assertNull(timeZone("2025:06:03 10:30:00", taken))
        assertNull(timeZone("    :  :     :  :  ", taken))
        assertNull(timeZone(null, taken))
        assertNull(timeZone("2025:06:01 10:30:00", null))
    }

    @Test fun distanceIsMeasuredToTheLineAndNotOnlyItsPoints() {
        val place = Placement(Framing().placement(100, 100), 100, 100)
        val line = Stroke(-1, 0.01f, listOf(0f, 0.5f, 1f, 0.5f))
        assertEquals(20f, place.distance(line, 50f, 70f), 0.01f)
        assertEquals(10f, place.distance(line.copy(points = listOf(0.5f, 0.5f)), 60f, 50f), 0.01f)
    }

    @Test fun editsSavedBeforeRawExistedStillOpen() {
        val edit = Json.decodeFromString<Edit>("""{"look":{"exposure":0.5},"marks":[]}""")
        assertEquals(Edit(Look(exposure = 0.5f)), edit)
        val raw = Edit(raw = RawSettings(exposure = -1f, kelvin = 4000f))
        assertEquals(raw, Json.decodeFromString<Edit>(Json.encodeToString(raw)))
    }

    @Test fun theModelSeesWhatIsCoveredAndItsSurroundings() {
        fun around(x: Float, y: Float, size: Float, width: Int = 4000, height: Int = 3000) =
            Surroundings.of(Removal(listOf(Stroke(0, size, listOf(x, y)))), width, height)
        // 400 pixels covered in the middle, so 800 are seen.
        assertEquals(Surroundings(1600, 1100, 800, 800), around(0.5f, 0.5f, 0.1f))
        // Small things still get the model's full resolution, and the corner stays inside the photo.
        assertEquals(Surroundings(0, 0, 512, 512), around(0f, 0f, 0.01f))
        assertEquals(Surroundings(0, 0, 4000, 3000), around(0.5f, 0.5f, 0.9f))
        assertEquals(Surroundings(0, 0, 300, 200), around(0.5f, 0.5f, 0.1f, 300, 200))
        assertNull(around(1.5f, 0.5f, 0.1f))
    }
}
