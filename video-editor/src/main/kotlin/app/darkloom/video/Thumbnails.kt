package app.darkloom.video

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small pictures for the timeline, found one at a time as they come into view. */
internal class Thumbnails(private val files: VideoFiles, private val scope: CoroutineScope) {
    private data class Key(val uri: String, val timeMs: Long)

    private val found = object : LruCache<Key, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: ImageBitmap) = value.width * value.height * 4
    }
    private val unreadable = HashSet<Key>()

    /** Newest last, because what the user looks at now matters most. */
    private val wanted = LinkedHashSet<Key>()
    private var job: Job? = null
    private var loaded by mutableIntStateOf(0)

    /** Null until found. Whatever drew it draws again when more arrive. Main thread only. */
    fun at(uri: String, timeMs: Long): ImageBitmap? {
        loaded
        val key = Key(uri, timeMs)
        found[key]?.let { return it }
        if (key in unreadable) return null
        wanted.remove(key)
        wanted.add(key)
        while (wanted.size > 60) wanted.remove(wanted.first())
        if (job?.isActive != true) job = scope.launch { load() }
        return null
    }

    private suspend fun load() {
        while (wanted.isNotEmpty()) {
            val key = wanted.last()
            val frame: Bitmap? = withContext(Dispatchers.IO) { files.frame(key.uri, key.timeMs, 160, exact = false) }
            wanted.remove(key)
            if (frame == null) unreadable.add(key) else found.put(key, frame.asImageBitmap())
            loaded++
        }
    }
}
