package app.darkloom.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.darkloom.design.pressable
import coil3.ImageLoader
import coil3.compose.AsyncImage

/** The user's own albums. */
@Composable
internal fun AlbumGrid(library: Library, pictures: ImageLoader, bottom: Dp, onOpen: (Place) -> Unit) {
    val albums = remember(library) {
        val favourites = library.itemsIn(Place.Favourites)
        listOf(
            Album(Place.Favourites, "Favourites", favourites.firstOrNull(), favourites.size),
            Album(Place.Trash, "Trash", null, library.trash.size),
        ) + library.userAlbums()
    }
    CardGrid(bottom) {
        items(albums, key = { it.place.toString() }) { AlbumCard(it, pictures, onOpen) }
    }
}

/** The folders the user browses. Others are only suggested. */
@Composable
internal fun FolderGrid(
    library: Library,
    pictures: ImageLoader,
    bottom: Dp,
    onPassOver: (List<PhoneFolder>) -> Unit,
    onOpen: (Place) -> Unit,
) {
    val folders = remember(library) { library.folderAlbums() }
    val suggested = library.suggestions.filter { it.id !in library.settings.passedOver }
    CardGrid(bottom) {
        if (suggested.isNotEmpty()) {
            item(key = "suggestions", span = { GridItemSpan(maxLineSpan) }) {
                Suggestions(suggested, onChoose = { onOpen(Place.ChooseFolders) }, onPassOver = { onPassOver(suggested) })
            }
        }
        items(folders, key = { it.place.toString() }) { AlbumCard(it, pictures, onOpen) }
        // Always there and always the same, so that it does not tell whether anything is private.
        item(key = "private") { Card("Private", "Locked", R.drawable.gallery_lock) { onOpen(Place.Private) } }
        item(key = "choose") {
            Card("Choose folders", "Add or remove", R.drawable.gallery_folder_add) { onOpen(Place.ChooseFolders) }
        }
    }
}

@Composable
internal fun PrivateGrid(library: Library, pictures: ImageLoader, note: String, bottom: Dp, onOpen: (Place) -> Unit) {
    val folders = remember(library) { library.privateAlbums() }
    CardGrid(bottom) {
        item(key = "note", span = { GridItemSpan(maxLineSpan) }) {
            Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        items(folders, key = { it.place.toString() }) { AlbumCard(it, pictures, onOpen) }
        if (library.privateTrash.isNotEmpty()) {
            item(key = "trash") {
                AlbumCard(Album(Place.PrivateTrash, "Trash", null, library.privateTrash.size), pictures, onOpen)
            }
        }
    }
}

@Composable
private fun CardGrid(bottom: Dp, content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottom + 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
}

@Composable
private fun Suggestions(folders: List<PhoneFolder>, onChoose: () -> Unit, onPassOver: () -> Unit) {
    val names = folders.take(3).joinToString { it.name }
    val more = if (folders.size > 3) " and ${folders.size - 3} more" else ""
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.large).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("More to browse", style = MaterialTheme.typography.titleMedium)
        Text(
            "$names$more. Darkloom leaves these folders out until you add them.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onChoose) { Text("See folders") }
            TextButton(onClick = onPassOver) { Text("No thanks") }
        }
    }
}

@Composable
private fun AlbumCard(album: Album, pictures: ImageLoader, onOpen: (Place) -> Unit) {
    val icon = when (album.place) {
        Place.Trash, Place.PrivateTrash -> R.drawable.gallery_delete
        Place.Favourites -> R.drawable.gallery_favourite
        else -> R.drawable.gallery_album
    }
    Card(album.name, "%,d".format(album.count), icon, album.cover, pictures) { onOpen(album.place) }
}

/** Shows [cover], or [icon] if there is none. */
@Composable
private fun Card(
    name: String,
    note: String,
    icon: Int,
    cover: MediaItem? = null,
    pictures: ImageLoader? = null,
    onOpen: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    Column(
        Modifier.fillMaxWidth().pressable(interactions)
            .clickable(interactions, null, role = Role.Button, onClick = onOpen),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.2f).clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            if (cover != null && pictures != null) {
                AsyncImage(cover.thumbnail, null, pictures, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(painterResource(icon), null, Modifier.size(32.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(
            name,
            Modifier.padding(top = 8.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}
