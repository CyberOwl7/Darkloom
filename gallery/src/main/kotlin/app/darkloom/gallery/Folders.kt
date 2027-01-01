package app.darkloom.gallery

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A folder with photos or videos in it. [id] is Android's, and always the same for the same [path]. */
data class PhoneFolder(val id: Long, val name: String, val path: String, val count: Int)

/** Where the photos of a folder appear. */
enum class FolderUse {
    /** In the timeline, and under Folders. */
    TIMELINE,

    /** Only under Folders, in albums and in search. */
    FOLDERS,

    /** Nowhere. Darkloom then knows only the folder's name and how much is in it. */
    OFF,
}

/** What the user decided about folders. Everything else follows from what a folder holds. */
data class FolderSettings(
    val uses: Map<Long, FolderUse> = emptyMap(),
    val private: Set<Long> = emptySet(),
    /** Suggestions the user does not want to see again. */
    val passedOver: Set<Long> = emptySet(),
    /** Whether the user has read what private means. */
    val knowsPrivate: Boolean = false,
) {
    fun useOf(folder: PhoneFolder): FolderUse =
        uses[folder.id] ?: if (holdsCameraPhotos(folder.path)) FolderUse.TIMELINE else FolderUse.OFF

    fun isShown(folder: PhoneFolder) = folder.id !in private && useOf(folder) != FolderUse.OFF

    /** Folders that may be worth adding, fullest first. */
    fun suggestions(folders: List<PhoneFolder>): List<PhoneFolder> = folders
        .filter { it.count > 0 && it.id !in private && useOf(it) == FolderUse.OFF && isWorthAdding(it.path) }
        .sortedByDescending { it.count }
}

/** Folders that cameras use. 100ANDRO and the like follow the standard for cameras. Darkloom saves edited copies in two more. */
private val CAMERA_FOLDER =
    Regex("dcim/(camera|opencamera|open camera|expert raw|raw|darkloom|\\d{3}[a-z0-9_]{5})/.*|(pictures|movies)/darkloom/")

internal fun holdsCameraPhotos(path: String) = CAMERA_FOLDER.matches(path.lowercase())

/** Where people find pictures they saved themselves. Apps keep the rest in folders of their own. */
private val WORTH_ADDING = Regex("(dcim|pictures|movies|download)/.*|.*(whatsapp (images|video|animated gifs)|telegram|signal).*")
private val CLUTTER = Regex("sticker|/sent/|thumbnail|profile photos|cache|/\\.")

internal fun isWorthAdding(path: String) = path.lowercase().let { WORTH_ADDING.matches(it) && !CLUTTER.containsMatchIn(it) }

/** Keeps the [FolderSettings] on the phone. */
class FolderChoices(context: Context) {
    private val saved = context.getSharedPreferences("gallery-folders", Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(
        FolderSettings(
            uses = saved.all.entries.filter { it.key.startsWith(USE) }.mapNotNull { (key, value) ->
                val use = FolderUse.entries.find { it.name == value } ?: return@mapNotNull null
                key.removePrefix(USE).toLongOrNull()?.let { it to use }
            }.toMap(),
            private = ids(PRIVATE),
            passedOver = ids(PASSED_OVER),
            knowsPrivate = saved.getBoolean(KNOWS_PRIVATE, false),
        ),
    )
    val settings: StateFlow<FolderSettings> = mutableSettings.asStateFlow()

    fun use(folder: Long, use: FolderUse) {
        saved.edit().putString(USE + folder, use.name).apply()
        mutableSettings.value = settings.value.let { it.copy(uses = it.uses + (folder to use)) }
    }

    /** What the folder was used for is kept, so that it comes back to the same place. */
    fun makePrivate(folder: Long, value: Boolean) {
        val now = settings.value
        val private = if (value) now.private + folder else now.private - folder
        saved.edit().putStringSet(PRIVATE, private.mapTo(HashSet()) { "$it" }).putBoolean(KNOWS_PRIVATE, true).apply()
        mutableSettings.value = now.copy(private = private, knowsPrivate = true)
    }

    fun passOver(folders: List<PhoneFolder>) {
        val passed = settings.value.passedOver + folders.map { it.id }
        saved.edit().putStringSet(PASSED_OVER, passed.mapTo(HashSet()) { "$it" }).apply()
        mutableSettings.value = settings.value.copy(passedOver = passed)
    }

    private fun ids(key: String) = saved.getStringSet(key, null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    private companion object {
        const val USE = "use:"
        const val PRIVATE = "private"
        const val PASSED_OVER = "passed-over"
        const val KNOWS_PRIVATE = "knows-private"
    }
}
