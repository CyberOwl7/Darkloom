package app.darkloom.codes

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A code the user opened before. */
@Serializable
internal data class PastCode(val text: String, val timeMs: Long)

/** The codes the user opened, newest first, in one small file. */
internal class CodeHistory(private val file: File) {
    fun load(): List<PastCode> = try {
        Json.decodeFromString(file.readText())
    } catch (_: IOException) {
        emptyList()
    } catch (_: SerializationException) {
        emptyList()
    }

    /** Written beside the old file first, so that a crash cannot leave half a list. */
    fun save(codes: List<PastCode>) {
        if (codes.isEmpty()) {
            file.delete()
            return
        }
        val new = File(file.path + ".new")
        new.writeText(Json.encodeToString(codes))
        // Unlike renameTo, this replaces the old file on Windows too, where the tests also run.
        Files.move(new.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val LONGEST = 200

        /** A code that is opened again moves to the top. */
        fun List<PastCode>.with(code: PastCode) = (listOf(code) + filter { it.text != code.text }).take(LONGEST)
    }
}
