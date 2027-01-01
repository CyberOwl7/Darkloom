package app.darkloom.gallery

import android.app.Application
import android.app.PendingIntent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import java.util.ArrayDeque

class GalleryViewModel(app: Application) : AndroidViewModel(app) {
    private val media = MediaLibrary(app.contentResolver)
    private val database = AlbumDatabase.open(app)
    private val albums = database.albums()
    val pictures = pictureLoader(app)

    // Where the user is. Kept here so that a trip to the camera returns to the same spot.
    var showAlbums by mutableStateOf(false)
    var place by mutableStateOf<Place>(Place.All)
    var viewing by mutableStateOf<Long?>(null)

    /** What is being searched for. Null while search is closed. */
    var query by mutableStateOf<String?>(null)

    private val access = MutableStateFlow(0)

    /** Null until the first read finishes. */
    val library: StateFlow<Library?> = combine(
        items(),
        albums.albums(),
        albums.items(),
    ) { (items, trash), names, members ->
        Library(
            items = items,
            trash = trash,
            albumItems = members.groupBy({ it.albumId }, { it.mediaId }).mapValues { it.value.toSet() },
            albumNames = names.associate { it.id to it.name },
        )
    }.onEach { VideoMoments.forgetOthers(app, it.items) }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun items(): Flow<Pair<List<MediaItem>, List<MediaItem>>> = access.flatMapLatest {
        media.changes().transform {
            emit(loadWhenReady())
            // Saving one photo sends several changes. Those that arrive during this wait share the next read.
            delay(200)
        }
    }.flowOn(Dispatchers.IO)

    /** Android's photo storage is briefly missing while it restarts, and reading it then fails. */
    private suspend fun loadWhenReady(): Pair<List<MediaItem>, List<MediaItem>> {
        while (true) {
            try {
                return media.load(trashed = false) to media.load(trashed = true)
            } catch (_: IllegalArgumentException) {
                delay(1_000)
            }
        }
    }

    /** Android does not announce that the user allowed more photos, so the screen says so. */
    fun accessChanged() {
        access.value++
    }

    // Changing files. Android may ask the user, so the screen has to launch each request.

    var request by mutableStateOf<PendingIntent?>(null)
        private set
    private val waiting = ArrayDeque<PendingIntent>()
    private var onDone: () -> Unit = {}

    fun favourite(items: List<MediaItem>, value: Boolean, onDone: () -> Unit = {}) =
        ask(items, onDone) { media.favourite(it, value) }

    fun trash(items: List<MediaItem>, onDone: () -> Unit = {}) = ask(items, onDone) { media.trash(it, true) }

    fun restore(items: List<MediaItem>, onDone: () -> Unit = {}) = ask(items, onDone) { media.trash(it, false) }

    fun deleteForGood(items: List<MediaItem>, onDone: () -> Unit = {}) = ask(items, onDone, media::delete)

    private fun ask(items: List<MediaItem>, onDone: () -> Unit, create: (List<MediaItem>) -> PendingIntent) {
        if (items.isEmpty() || request != null) return
        // One request has to fit in a single message to the media service.
        items.chunked(REQUEST_SIZE).mapTo(waiting, create)
        this.onDone = onDone
        request = waiting.poll()
    }

    fun answered(agreed: Boolean) {
        if (!agreed) waiting.clear()
        request = waiting.poll()
        if (request == null && agreed) onDone()
    }

    fun createAlbum(name: String, items: List<MediaItem>) = viewModelScope.launch {
        val id = albums.create(AlbumRow(name = name.trim()))
        albums.add(items.map { AlbumItemRow(id, it.id) })
    }

    fun addToAlbum(id: Long, items: List<MediaItem>) = viewModelScope.launch {
        albums.add(items.map { AlbumItemRow(id, it.id) })
    }

    fun removeFromAlbum(id: Long, items: List<MediaItem>) = viewModelScope.launch {
        // SQLite limits how many values one statement can take.
        items.map { it.id }.chunked(REQUEST_SIZE).forEach { albums.remove(id, it) }
    }

    fun renameAlbum(id: Long, name: String) = viewModelScope.launch { albums.rename(id, name.trim()) }

    fun deleteAlbum(id: Long) = viewModelScope.launch { albums.delete(id) }

    override fun onCleared() {
        pictures.shutdown()
        database.close()
    }

    private companion object {
        const val REQUEST_SIZE = 500
    }
}
