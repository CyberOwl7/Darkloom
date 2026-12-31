package app.darkloom.gallery

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** One photo or video on the phone. [id] is its MediaStore id. */
data class MediaItem(
    val id: Long,
    val isVideo: Boolean,
    val takenMs: Long,
    val modifiedS: Long,
    val durationMs: Long,
    val folderId: Long,
    val folderName: String,
    val isFavourite: Boolean,
    val mimeType: String,
) {
    /** The camera saves these beside a JPEG with the same name. */
    val isRaw get() = mimeType == "image/x-adobe-dng"
}

/**
 * When a photo was taken, or the closest thing Android knows. Missing dates are 0. Downloads often have no
 * date taken, a copied file keeps its older modified date, and a file saved just now has no modified date yet.
 */
internal fun bestDateMs(takenMs: Long, addedS: Long, modifiedS: Long): Long =
    if (takenMs > 0) takenMs else (listOf(addedS, modifiedS).filter { it > 0 }.minOrNull() ?: 0) * 1000

/** A folder on the phone, which every app sees, or an album kept only in Darkloom. */
data class Album(val place: Place, val name: String, val cover: MediaItem?, val count: Int)

/** A set of photos the grid can show. */
sealed interface Place {
    data object All : Place
    data object Favourites : Place
    data object Trash : Place
    data class Folder(val id: Long) : Place
    data class UserAlbum(val id: Long) : Place
}

/** Everything the gallery shows. Both lists are newest first. */
data class Library(
    val items: List<MediaItem> = emptyList(),
    val trash: List<MediaItem> = emptyList(),
    /** Photos in each of the user's albums, by album id. */
    val albumItems: Map<Long, Set<Long>> = emptyMap(),
    val albumNames: Map<Long, String> = emptyMap(),
) {
    fun itemsIn(place: Place): List<MediaItem> = when (place) {
        Place.All -> items
        Place.Favourites -> items.filter { it.isFavourite }
        Place.Trash -> trash
        is Place.Folder -> items.filter { it.folderId == place.id }
        is Place.UserAlbum -> albumItems[place.id].orEmpty().let { ids -> items.filter { it.id in ids } }
    }

    fun userAlbums(): List<Album> = albumNames.map { (id, name) ->
        val inside = itemsIn(Place.UserAlbum(id))
        Album(Place.UserAlbum(id), name, inside.firstOrNull(), inside.size)
    }.sortedBy { it.name.lowercase() }

    /** Folders with the most recently used first. */
    fun folders(): List<Album> = items.groupBy { it.folderId }.map { (id, inside) ->
        Album(Place.Folder(id), inside.first().folderName, inside.first(), inside.size)
    }
}

/** What one cell of the grid holds: a month title or a photo. */
sealed interface GridEntry {
    data class Month(val month: YearMonth) : GridEntry
    data class Photo(val item: MediaItem) : GridEntry
}

/** Puts a title before each month. [items] must be newest first. */
fun withMonths(items: List<MediaItem>, zone: ZoneId): List<GridEntry> = buildList(items.size + 64) {
    // Working out a month is slow, so it is done once per month and not once per photo.
    var monthStartMs = Long.MAX_VALUE
    for (item in items) {
        if (item.takenMs < monthStartMs) {
            val month = YearMonth.from(Instant.ofEpochMilli(item.takenMs).atZone(zone))
            monthStartMs = month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
            add(GridEntry.Month(month))
        }
        add(GridEntry.Photo(item))
    }
}

/** The month showing at [index], for the label beside the fast scroller. */
fun monthAt(entries: List<GridEntry>, index: Int): YearMonth? {
    for (i in index.coerceAtMost(entries.lastIndex) downTo 0) {
        (entries[i] as? GridEntry.Month)?.let { return it.month }
    }
    return null
}
