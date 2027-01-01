package app.darkloom.search

import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** [read] of [total] photos can be searched. [total] is 0 until the first count. */
data class IndexState(val isOn: Boolean, val read: Int = 0, val total: Int = 0)

/**
 * Remembers what is in each photo so it can be searched. Everything stays in the app's own storage.
 * It is off until the user turns it on.
 */
class PhotoIndex private constructor(private val context: Context) {
    private val settings = context.getSharedPreferences("search", Context.MODE_PRIVATE)
    private val database by lazy { WordDatabase.open(context) }
    private val words get() = database.words()
    private val jobs = checkNotNull(context.getSystemService(JobScheduler::class.java))

    /** Only one reader at a time, because the screen and the job can both ask. */
    private val reading = Mutex()

    private val mutableState = MutableStateFlow(IndexState(isOn = settings.getBoolean(ON, false)))
    val state: StateFlow<IndexState> = mutableState.asStateFlow()

    /** The only folders it may look into. Null until the gallery has said which, and then nothing is read. */
    @Volatile
    private var folders: Set<Long>? =
        settings.getStringSet(FOLDERS, null)?.mapNotNullTo(HashSet()) { it.toLongOrNull() }

    init {
        if (state.value.isOn) schedule()
    }

    fun turnOn() {
        settings.edit().putBoolean(ON, true).apply()
        mutableState.update { it.copy(isOn = true) }
        schedule()
    }

    /** Also deletes everything it has remembered. */
    suspend fun turnOff() {
        settings.edit().putBoolean(ON, false).apply()
        mutableState.value = IndexState(isOn = false)
        jobs.cancel(JOB_ID)
        reading.withLock { words.forgetEverything() }
    }

    /** Leaves out photos outside [allowed], and forgets what it knows about them. */
    suspend fun limitTo(allowed: Set<Long>) {
        if (allowed == folders) return
        folders = allowed
        // Finishes even when the screen closes, because one of these folders may have just become private.
        withContext(NonCancellable + Dispatchers.IO) {
            if (state.value.isOn) {
                reading.withLock { forgetAllBut(photosOnPhone(allowed), words.photos().map { it.id }) }
            }
            // Saved last. If this is cut short, the next start does it again.
            settings.edit().putStringSet(FOLDERS, allowed.mapTo(HashSet()) { "$it" }).apply()
        }
    }

    private suspend fun forgetAllBut(photos: List<Photo>, known: Collection<Long>) =
        words.forget((known - photos.mapTo(HashSet()) { it.id }).toList())

    /** Photos with something that starts with [word]. */
    suspend fun find(word: String): Set<Long> {
        if (!state.value.isOn) return emptySet()
        return matchQuery(word)?.let { words.find(it).toSet() }.orEmpty()
    }

    /** Reads every new or changed photo, newest first, and forgets those that are gone. Can be cancelled. */
    suspend fun update() = withContext(Dispatchers.IO) {
        reading.withLock {
            // Starts again when the folders change meanwhile.
            do {
                val allowed = folders ?: return@withLock
                readAll(allowed)
            } while (allowed != folders)
        }
    }

    private suspend fun readAll(allowed: Set<Long>) {
        if (!state.value.isOn) return
        val onPhone = photosOnPhone(allowed)
        val known = words.photos().associateBy { it.id }
        forgetAllBut(onPhone, known.keys)
        val left = toRead(onPhone, known)
        show(onPhone.size - left.size, onPhone.size)
        if (left.isEmpty()) return
        PhotoReader(context).use { reader ->
            for ((index, photo) in left.withIndex()) {
                if (!state.value.isOn || allowed != folders) return
                read(reader, photo, known[photo.id])
                show(onPhone.size - left.size + index + 1, onPhone.size)
            }
        }
    }

    private suspend fun read(reader: PhotoReader, photo: Photo, before: PhotoRow?) {
        val tries = before?.takeIf { it.modifiedS == photo.modifiedS }?.tries ?: 0
        val row = PhotoRow(photo.id, photo.modifiedS, tries + 1, done = false)
        // Written first, so a photo that crashes the app is not tried for ever.
        words.put(row)
        val found = try {
            reader.read(photo)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { words.put(row.copy(tries = tries)) }
            throw e
        } catch (_: Exception) {
            // Damaged, or deleted since the list was made.
            return
        }
        words.save(row.copy(done = true), found)
    }

    private fun show(read: Int, total: Int) = mutableState.update { if (it.isOn) it.copy(read = read, total = total) else it }

    /** The rest is read while the phone charges, so a large library does not drain the battery. */
    @SuppressLint("MissingPermission")
    private fun schedule() {
        if (jobs.getPendingJob(JOB_ID) != null) return
        jobs.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, IndexJob::class.java)).setRequiresCharging(true).build(),
        )
    }

    private fun photosOnPhone(allowed: Set<Long>): List<Photo> {
        if (allowed.isEmpty()) return emptyList()
        val query = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})" +
                    " AND ${MediaColumns.BUCKET_ID} IN (${allowed.joinToString()})",
            )
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaColumns._ID} DESC")
        }
        val columns = arrayOf(
            MediaColumns._ID, FileColumns.MEDIA_TYPE, MediaColumns.DATE_MODIFIED, MediaColumns.MIME_TYPE,
        )
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        return context.contentResolver.query(files, columns, query, null)?.use { row ->
            buildList(row.count) {
                while (row.moveToNext()) {
                    add(
                        Photo(
                            id = row.getLong(0),
                            isVideo = row.getInt(1) == FileColumns.MEDIA_TYPE_VIDEO,
                            modifiedS = row.getLong(2),
                            mimeType = row.getString(3).orEmpty(),
                        ),
                    )
                }
            }
        }.orEmpty()
    }

    companion object {
        private const val ON = "on"
        private const val FOLDERS = "folders"
        internal const val JOB_ID = 4201

        @SuppressLint("StaticFieldLeak") // Holds the application context, which lives as long as the app.
        private var instance: PhotoIndex? = null

        /** The screen and the job share one. */
        @Synchronized
        fun get(context: Context): PhotoIndex =
            instance ?: PhotoIndex(context.applicationContext).also { instance = it }
    }
}
