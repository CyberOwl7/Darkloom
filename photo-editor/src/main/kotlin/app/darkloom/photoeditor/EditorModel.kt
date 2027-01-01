package app.darkloom.photoeditor

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.darkloom.core.Filters
import app.darkloom.core.Look
import app.darkloom.core.NamedLook
import app.darkloom.engine.LookStore
import app.darkloom.engine.PhotoPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/** One photo being edited. */
internal class EditorModel(context: Context, private val photo: Uri) {
    /** For small writes that should finish even if the user leaves the editor. */
    private val scope = MainScope()
    private val files = PhotoFiles(context)
    private val looks = LookStore(context)
    private var opened: OpenedPhoto? = null

    var history by mutableStateOf(History(Edit()))
        private set
    val edit get() = history.current

    /** The whole photo at screen size, before and after the look. The crop and marks are drawn over it. */
    var original by mutableStateOf<Bitmap?>(null)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var isSaving by mutableStateOf(false)
        private set

    var savedLooks by mutableStateOf(emptyList<NamedLook>())
        private set
    val samples = mutableStateMapOf<Look, Bitmap>()

    /** True when the photo is a copy from an earlier edit, so saving can replace that copy. */
    val canUpdateCopy get() = opened?.copy != null
    val hasChanges get() = original != null && edit != opened?.edit

    /** Runs for as long as the editor is open: loads the photo, then follows every change to the look. */
    suspend fun run(continueDraft: Boolean) {
        val (found, bitmap, draft) = attempt {
            val found = files.open(photo)
            val draft = if (continueDraft) files.loadDraft(photo) else null
            files.deleteDraft()
            Triple(found, screenSized(found.source), draft)
        } ?: return
        if (found.sourceIsGone) {
            message = "The original photo was changed or removed, so its earlier edits can't be adjusted."
        }
        opened = found
        history = History(found.edit).apply { draft?.let(::change) }
        original = bitmap
        attempt { looks.load() }?.let { savedLooks = it }

        // The GPU belongs to one thread, so every preview runs on this one.
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { thread ->
            val renderer = attempt(thread) { PhotoPreview() } ?: return
            try {
                coroutineScope {
                    launch {
                        snapshotFlow { edit.look }.conflate().collect { look ->
                            attempt(thread) { renderer.render(bitmap, look) }?.let { preview = it }
                        }
                    }
                    launch {
                        val sample = withContext(Dispatchers.Default) { sample(bitmap) }
                        snapshotFlow { Filters.all + savedLooks }.collect { all ->
                            for (look in all.map { it.look }.filter { it !in samples }) {
                                attempt(thread) { renderer.render(sample, look) }?.let { samples[look] = it }
                            }
                        }
                    }
                }
            } finally {
                withContext(NonCancellable + thread) { renderer.close() }
            }
        }
    }

    private fun screenSized(source: Uri): Bitmap {
        val bitmap = files.decode(source, SCREEN_PIXELS)
        return if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** A small square from the middle, for the filter buttons. */
    private fun sample(photo: Bitmap): Bitmap {
        val side = minOf(photo.width, photo.height)
        val square = Bitmap.createBitmap(photo, (photo.width - side) / 2, (photo.height - side) / 2, side, side)
        return square.scale(minOf(side, SAMPLE_PIXELS)).copy(Bitmap.Config.ARGB_8888, false).apply { gainmap = null }
    }

    private fun Bitmap.scale(side: Int) = Bitmap.createScaledBitmap(this, side, side, true)

    // Changing the edit. Drags show at once and become one undo step when the finger lifts.

    fun drag(change: Edit.() -> Edit) = history.drag(edit.change())

    fun settle() = history.settle()

    fun change(change: Edit.() -> Edit) = history.change(edit.change())

    fun saveLook(name: String) = storeLooks(savedLooks.filter { it.name != name } + NamedLook(name, edit.look))

    fun deleteLook(look: NamedLook) = storeLooks(savedLooks - look)

    private fun storeLooks(all: List<NamedLook>) {
        savedLooks = all
        scope.launch { attempt { looks.save(all) } }
    }

    /** Saves at full size. Returns the saved photo, or null if that failed, with the reason in [message]. */
    suspend fun save(updateCopy: Boolean): Uri? {
        val from = opened ?: return null
        history.settle()
        isSaving = true
        try {
            return attempt { files.save(from.source, edit, from.copy.takeIf { updateCopy }) }
        } finally {
            isSaving = false
        }
    }

    /** Keeps unsaved work in case Android closes the app while it is out of sight. */
    fun keepDraft() {
        if (hasChanges) scope.launch { attempt { files.saveDraft(photo, edit) } }
    }

    fun messageSeen() {
        message = null
    }

    /** Runs slow work in the background and turns a failure into a message on screen. */
    private suspend fun <T> attempt(on: CoroutineContext = Dispatchers.Default, work: () -> T): T? = try {
        withContext(on) { work() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        message = "That didn't work: ${e.message}"
        null
    } catch (_: OutOfMemoryError) {
        message = "This photo is too large for the phone's memory."
        null
    }

    private companion object {
        const val SCREEN_PIXELS = 2048
        const val SAMPLE_PIXELS = 192
    }
}
