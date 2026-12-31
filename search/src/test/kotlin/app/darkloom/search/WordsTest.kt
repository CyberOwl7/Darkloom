package app.darkloom.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordsTest {
    private fun photo(id: Long, modified: Long = 1) = Photo(id, isVideo = false, modifiedS = modified, mimeType = "image/jpeg")

    @Test fun readsNewAndChangedPhotosFirstAndFailuresLast() {
        val known = listOf(
            PhotoRow(5, modifiedS = 1, tries = 1, done = false),
            PhotoRow(4, modifiedS = 1, tries = 1, done = true),
            PhotoRow(3, modifiedS = 0, tries = 1, done = true),
            PhotoRow(2, modifiedS = 1, tries = MAX_TRIES, done = false),
        ).associateBy { it.id }
        val left = toRead(listOf(photo(5), photo(4), photo(3), photo(2), photo(1)), known)
        assertEquals(listOf(3L, 1L, 5L), left.map { it.id })
    }

    @Test fun plurals() {
        assertEquals("cat*", matchQuery("Cat"))
        assertEquals("cats* OR cat*", matchQuery("cats"))
        assertEquals("beaches* OR beache* OR beach*", matchQuery("beaches"))
        assertEquals("babies* OR babie* OR baby* OR babi*", matchQuery("babies"))
        assertEquals("dress*", matchQuery("dress"))
        assertEquals("bus*", matchQuery("bus"))
    }

    @Test fun commandsAndPunctuationAreNotPassedOn() {
        assertEquals("or*", matchQuery("OR"))
        assertEquals("ab*", matchQuery("\"a*b"))
        assertNull(matchQuery("*\""))
    }
}
