package app.darkloom.gallery

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

private val MONTH = DateTimeFormatter.ofPattern("LLLL yyyy")
private val DAY = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)

@Composable
internal fun MediaGrid(
    items: List<MediaItem>,
    pictures: ImageLoader,
    selection: Set<Long>,
    onOpen: (MediaItem) -> Unit,
    onToggle: (MediaItem) -> Unit,
) {
    val entries = remember(items) { withMonths(items, ZoneId.systemDefault()) }
    val state = rememberLazyGridState()
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(88.dp),
            state = state,
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(
                entries.size,
                key = {
                    when (val entry = entries[it]) {
                        is GridEntry.Month -> entry.month.toString()
                        is GridEntry.Photo -> entry.item.id
                    }
                },
                span = { GridItemSpan(if (entries[it] is GridEntry.Month) maxLineSpan else 1) },
                contentType = { entries[it] is GridEntry.Month },
            ) {
                when (val entry = entries[it]) {
                    is GridEntry.Month -> Text(
                        MONTH.format(entry.month),
                        Modifier.padding(start = 12.dp, top = 20.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    is GridEntry.Photo -> Cell(
                        entry.item, pictures,
                        isSelected = entry.item.id in selection,
                        isSelecting = selection.isNotEmpty(),
                        onOpen, onToggle,
                    )
                }
            }
        }
        if (entries.size > 150) FastScroller(state, entries, Modifier.align(Alignment.CenterEnd))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cell(
    item: MediaItem,
    pictures: ImageLoader,
    isSelected: Boolean,
    isSelecting: Boolean,
    onOpen: (MediaItem) -> Unit,
    onToggle: (MediaItem) -> Unit,
) {
    Box(
        Modifier.aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(
                onLongClick = { onToggle(item) },
                onClick = { if (isSelecting) onToggle(item) else onOpen(item) },
            )
            .semantics {
                contentDescription = describe(item)
                selected = isSelected
            },
    ) {
        AsyncImage(
            model = item.thumbnail,
            contentDescription = null,
            imageLoader = pictures,
            modifier = Modifier.fillMaxSize().padding(if (isSelected) 10.dp else 0.dp),
            contentScale = ContentScale.Crop,
        )
        val note = if (item.isVideo) length(item.durationMs) else if (item.isRaw) "RAW" else null
        if (note != null) {
            Text(
                note,
                Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (item.isFavourite) {
            Icon(
                painterResource(R.drawable.gallery_favourite), null,
                Modifier.align(Alignment.BottomStart).padding(4.dp).size(16.dp), tint = Color.White,
            )
        }
        if (isSelected) {
            Icon(
                painterResource(R.drawable.gallery_check), null,
                Modifier.align(Alignment.TopStart).padding(4.dp), tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

internal fun describe(item: MediaItem): String {
    val date = DAY.format(Instant.ofEpochMilli(item.takenMs).atZone(ZoneId.systemDefault()))
    return "${if (item.isVideo) "Video" else if (item.isRaw) "RAW photo" else "Photo"}, $date"
}

internal fun length(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds >= 3600) {
        "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        "%d:%02d".format(seconds / 60, seconds % 60)
    }
}

/** A handle to drag through years of photos. It names the month while being dragged. */
@Composable
private fun FastScroller(state: LazyGridState, entries: List<GridEntry>, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var dragged by remember { mutableStateOf<Float?>(null) }
    BoxWithConstraints(modifier.fillMaxHeight()) {
        val travel = with(LocalDensity.current) { (maxHeight - 56.dp).toPx() }.coerceAtLeast(1f)
        fun top(): Int {
            val shown = state.layoutInfo.visibleItemsInfo.size
            val last = (entries.size - shown).coerceAtLeast(1)
            return ((dragged ?: (state.firstVisibleItemIndex.toFloat() / last)).coerceIn(0f, 1f) * travel).roundToInt()
        }
        dragged?.let { at ->
            val month: YearMonth? = monthAt(entries, (at * entries.lastIndex).roundToInt())
            Text(
                month?.let(MONTH::format).orEmpty(),
                Modifier.align(Alignment.TopEnd)
                    .offset { IntOffset(0, top()) }
                    .padding(end = 44.dp, top = 10.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd)
                // Read during layout, so scrolling moves the handle without recomposing.
                .offset { IntOffset(0, top()) }
                .size(width = 32.dp, height = 56.dp)
                .pointerInput(entries, travel) {
                    detectVerticalDragGestures(
                        onDragStart = { dragged = top() / travel },
                        onDragEnd = { dragged = null },
                        onDragCancel = { dragged = null },
                    ) { change, by ->
                        change.consume()
                        val at = ((dragged ?: 0f) + by / travel).coerceIn(0f, 1f)
                        dragged = at
                        scope.launch { state.scrollToItem((at * entries.lastIndex).roundToInt()) }
                    }
                },
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier.padding(end = 4.dp).width(6.dp).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(3.dp)),
            )
        }
    }
}

@Composable
internal fun AlbumGrid(library: Library, pictures: ImageLoader, onOpen: (Place) -> Unit) {
    val own = remember(library) {
        val favourites = library.itemsIn(Place.Favourites)
        listOf(
            Album(Place.Favourites, "Favourites", favourites.firstOrNull(), favourites.size),
            Album(Place.Trash, "Trash", null, library.trash.size),
        ) + library.userAlbums()
    }
    val folders = remember(library) { library.folders() }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(own, key = { it.place.toString() }) { AlbumCard(it, pictures, onOpen) }
        if (folders.isNotEmpty()) {
            item(key = "folders", span = { GridItemSpan(maxLineSpan) }) {
                Text("Folders on this phone", style = MaterialTheme.typography.titleMedium)
            }
        }
        items(folders, key = { it.place.toString() }) { AlbumCard(it, pictures, onOpen) }
    }
}

@Composable
private fun AlbumCard(album: Album, pictures: ImageLoader, onOpen: (Place) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { onOpen(album.place) }) {
        Box(
            Modifier.aspectRatio(1.4f).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (album.cover != null) {
                AsyncImage(
                    album.cover.thumbnail, null, pictures, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                )
            } else {
                val icon = when (album.place) {
                    Place.Trash -> R.drawable.gallery_delete
                    Place.Favourites -> R.drawable.gallery_favourite
                    else -> R.drawable.gallery_add
                }
                Icon(painterResource(icon), null)
            }
        }
        Text(
            album.name,
            Modifier.padding(top = 6.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge,
        )
        Text("${album.count}", style = MaterialTheme.typography.bodySmall)
    }
}
