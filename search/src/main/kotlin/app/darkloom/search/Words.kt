package app.darkloom.search

/** A photo or video as the index knows it. A changed [modifiedS] means it has to be read again. */
data class Photo(val id: Long, val isVideo: Boolean, val modifiedS: Long, val mimeType: String)

/** After this many tries a photo is skipped, so one that crashes the reader cannot block the rest. */
internal const val MAX_TRIES = 2

/** What is left to read. New photos keep the order of [onPhone], and earlier failures come last. */
internal fun toRead(onPhone: List<Photo>, known: Map<Long, PhotoRow>): List<Photo> {
    val (retry, fresh) = onPhone.filter {
        val row = known[it.id]
        row == null || row.modifiedS != it.modifiedS || (!row.done && row.tries < MAX_TRIES)
    }.partition { known[it.id]?.modifiedS == it.modifiedS }
    return fresh + retry
}

/**
 * The full-text query for one typed word. It matches from the start of a word, so results appear while
 * typing, and finds "beach" for "beaches". Null if nothing in [word] can be searched for.
 */
internal fun matchQuery(word: String): String? {
    // Lower case also keeps SQLite from reading words such as OR as commands.
    val clean = word.lowercase().filter { it.isLetterOrDigit() }
    if (clean.isEmpty()) return null
    val forms = buildSet {
        add(clean)
        if (clean.length > 3 && clean.endsWith("s") && !clean.endsWith("ss")) {
            add(clean.dropLast(1))
            if (clean.length > 4 && clean.endsWith("ies")) add(clean.dropLast(3) + "y")
            if (clean.length > 4 && clean.endsWith("es")) add(clean.dropLast(2))
        }
    }
    return forms.joinToString(" OR ") { "$it*" }
}
