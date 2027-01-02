package app.darkloom.codes

import app.darkloom.codes.CodeHistory.Companion.with
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodeHistoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun keepsCodesAndForgetsThemAll() {
        val file = folder.root.resolve("codes.json")
        val history = CodeHistory(file)
        assertEquals(emptyList<PastCode>(), history.load())
        val codes = listOf(PastCode("b", 2), PastCode("a", 1))
        history.save(codes)
        history.save(codes)
        assertEquals(codes, CodeHistory(file).load())
        history.save(emptyList())
        assertFalse(file.exists())
    }

    @Test fun aDamagedFileIsAnEmptyHistory() {
        val file = folder.newFile("codes.json").apply { writeText("[{\"te") }
        assertEquals(emptyList<PastCode>(), CodeHistory(file).load())
    }

    @Test fun aCodeOpenedAgainMovesToTheTop() {
        val codes = listOf(PastCode("b", 2), PastCode("a", 1))
        assertEquals(listOf(PastCode("a", 3), PastCode("b", 2)), codes.with(PastCode("a", 3)))
        val full = List(CodeHistory.LONGEST) { PastCode("$it", 0) }
        assertEquals(CodeHistory.LONGEST, full.with(PastCode("new", 1)).size)
    }
}
