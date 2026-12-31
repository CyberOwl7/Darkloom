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

    /** Every photo and video this app may see, newest first. Reads the whole list in one go. */
    fun load(trashed: Boolean): List<MediaItem> {
        val query = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})",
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
                    // Downloads often have no date taken. A copied file keeps its older modified date.
                    takenMs = row.getLong(2).takeIf { it > 0 } ?: (minOf(row.getLong(3), row.getLong(4)) * 1000),
                    modifiedS = row.getLong(4),
                    durationMs = row.getLong(5),
                    folderId = row.getLong(6),
                    folderName = row.getString(7) ?: "Phone storage",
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
