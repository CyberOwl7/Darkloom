package app.darkloom.engine

import android.content.Context
import android.util.AtomicFile
import app.darkloom.core.NamedLook
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException

/** The looks the user saved, shared by every editor. Reads and writes a file, so call it in the background. */
class LookStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "looks.json"))
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<NamedLook> = try {
        json.decodeFromString(file.readFully().decodeToString())
    } catch (_: FileNotFoundException) {
        emptyList()
    }

    fun save(looks: List<NamedLook>) = file.writeText(json.encodeToString(looks))
}

/** Replaces the whole file, or leaves the old one if anything goes wrong. */
fun AtomicFile.writeText(text: String) {
    val stream = startWrite()
    try {
        stream.write(text.encodeToByteArray())
        finishWrite(stream)
    } catch (e: Exception) {
        failWrite(stream)
        throw e
    }
}
