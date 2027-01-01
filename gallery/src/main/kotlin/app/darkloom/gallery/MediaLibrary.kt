package app.darkloom.gallery

import android.app.PendingIntent
import android.content.ContentResolver
import android.content.ContentUris
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

val MediaItem.uri: Uri
    get() = ContentUris.withAppendedId(
        if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        },
        id,
    )

/** Reads and changes the phone's shared photo library. */
class MediaLibrary(private val resolver: ContentResolver) {
    private val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** Sends once at the start and again whenever any app changes the library. */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(files, true, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    /** Every folder with photos or videos that this app may see. Counts leave out the trash. */
    fun folders(): List<PhoneFolder> {
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, PHOTOS_AND_VIDEOS)
            // A folder whose photos are all in the trash has to be known too, to find them there.
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        val columns = arrayOf(
            MediaColumns.BUCKET_ID, MediaColumns.BUCKET_DISPLAY_NAME, MediaColumns.RELATIVE_PATH, MediaColumns.IS_TRASHED,
        )
        val found = HashMap<Long, PhoneFolder>()
        resolver.query(files, columns, query, null)?.use { row ->
            while (row.moveToNext()) {
                val id = row.getLong(0)
                val folder = found[id] ?: PhoneFolder(id, row.getString(1) ?: PHONE_STORAGE, row.getString(2).orEmpty(), 0)
                found[id] = if (row.getInt(3) == 1) folder else folder.copy(count = folder.count + 1)
            }
        }
        return found.values.sortedBy { it.name.lowercase() }
    }

    /** The photos and videos directly in [folders], newest first. Reads the whole list in one go. */
    fun load(trashed: Boolean, folders: Collection<Long>): List<MediaItem> {
        if (folders.isEmpty()) return emptyList()
        val query = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "$PHOTOS_AND_VIDEOS AND ${MediaColumns.BUCKET_ID} IN (${folders.joinToString()})",
            )
            putInt(
                MediaStore.QUERY_ARG_MATCH_TRASHED,
                if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE,
            )
        }
        val items = ArrayList<MediaItem>()
        resolver.query(files, COLUMNS, query, null)?.use { row ->
            items.ensureCapacity(row.count)
            while (row.moveToNext()) {
                items += MediaItem(
                    id = row.getLong(0),
                    isVideo = row.getInt(1) == FileColumns.MEDIA_TYPE_VIDEO,
                    takenMs = bestDateMs(takenMs = row.getLong(2), addedS = row.getLong(3), modifiedS = row.getLong(4)),
                    modifiedS = row.getLong(4),
                    durationMs = row.getLong(5),
                    folderId = row.getLong(6),
                    folderName = row.getString(7) ?: PHONE_STORAGE,
                    isFavourite = row.getInt(8) == 1,
                    mimeType = row.getString(9) ?: if (row.getInt(1) == FileColumns.MEDIA_TYPE_VIDEO) "video/*" else "image/*",
                )
            }
        }
        items.sortWith(compareByDescending(MediaItem::takenMs).thenByDescending(MediaItem::id))
        return items
    }

    // Each of these asks the user first, unless they allowed Darkloom to manage media.

    fun favourite(items: List<MediaItem>, value: Boolean): PendingIntent =
        MediaStore.createFavoriteRequest(resolver, items.map { it.uri }, value)

    fun trash(items: List<MediaItem>, value: Boolean): PendingIntent =
        MediaStore.createTrashRequest(resolver, items.map { it.uri }, value)

    /** Deletes for good. */
    fun delete(items: List<MediaItem>): PendingIntent =
        MediaStore.createDeleteRequest(resolver, items.map { it.uri })

    private companion object {
        const val PHONE_STORAGE = "Phone storage"
        const val PHOTOS_AND_VIDEOS =
            "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"
        val COLUMNS = arrayOf(
            MediaColumns._ID,
            FileColumns.MEDIA_TYPE,
            MediaColumns.DATE_TAKEN,
            MediaColumns.DATE_ADDED,
            MediaColumns.DATE_MODIFIED,
            MediaColumns.DURATION,
            MediaColumns.BUCKET_ID,
            MediaColumns.BUCKET_DISPLAY_NAME,
            MediaColumns.IS_FAVORITE,
            MediaColumns.MIME_TYPE,
        )
    }
}
