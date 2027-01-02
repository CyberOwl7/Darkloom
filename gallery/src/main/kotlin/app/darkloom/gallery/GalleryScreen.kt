package app.darkloom.gallery

import android.Manifest
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.darkloom.design.EmptyState
import app.darkloom.design.PillSwitch
import app.darkloom.design.RoundButton
import app.darkloom.design.ToolButton
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Access { NONE, CHOSEN_ONLY, ALL }

private val PERMISSIONS = arrayOf(
    Manifest.permission.READ_MEDIA_IMAGES,
    Manifest.permission.READ_MEDIA_VIDEO,
    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
)

private fun access(context: Context): Access {
    fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    return when {
        has(Manifest.permission.READ_MEDIA_IMAGES) && has(Manifest.permission.READ_MEDIA_VIDEO) -> Access.ALL
        PERMISSIONS.any(::has) -> Access.CHOSEN_ONLY
        else -> Access.NONE
    }
}

/**
 * [show] is a new photo to open as soon as Android lists it, and [onShown] says that it is open.
 * [onEdit] opens the editor for one item and [onCutOut] cuts the subject out of one photo. [extraMenu] adds the
 * app's own entries to the menu, by name. With [isHome], the user came to browse, so going back leaves the app
 * instead of opening the camera.
 */
@Composable
fun GalleryScreen(
    search: PhotoSearch,
    onOpenCamera: () -> Unit,
    onEdit: (MediaItem) -> Unit,
    onCutOut: (MediaItem) -> Unit,
    show: Uri? = null,
    onShown: () -> Unit = {},
    extraMenu: Map<String, () -> Unit> = emptyMap(),
    isHome: Boolean = false,
) {
    val context = LocalContext.current
    val model = viewModel<GalleryViewModel>()
    var access by remember { mutableStateOf(access(context)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        val now = access(context)
        if (now != access) {
            access = now
            model.accessChanged()
        }
        onPauseOrDispose { }
    }
    val permissions = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        asked = true
        access = access(context)
        // The user may have picked different photos while the kind of access stayed the same.
        model.accessChanged()
    }
    val change = rememberLauncherForActivityResult(StartIntentSenderForResult()) {
        model.answered(agreed = it.resultCode == android.app.Activity.RESULT_OK)
    }
    LaunchedEffect(model.request) {
        model.request?.let { change.launch(IntentSenderRequest.Builder(it.intentSender).build()) }
    }

    if (access == Access.NONE) {
        BackHandler(!isHome, onBack = onOpenCamera)
        AskForPhotos(asked, onAsk = { permissions.launch(PERMISSIONS) }, onOpenCamera)
    } else {
        Browser(
            model,
            search,
            onChooseMore = { permissions.launch(PERMISSIONS) }.takeIf { access == Access.CHOSEN_ONLY },
            onOpenCamera,
            onEdit,
            onCutOut,
            show,
            onShown,
            extraMenu,
            isHome,
        )
    }
}

@Composable
private fun AskForPhotos(asked: Boolean, onAsk: () -> Unit, onOpenCamera: () -> Unit) {
    val activity = LocalActivity.current
    // Android stops showing the question after two refusals; only its settings can change it then.
    val blocked = asked &&
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.READ_MEDIA_IMAGES) == false
    EmptyState(
        R.drawable.gallery_album,
        "Allow Darkloom to see your photos and videos to browse them here. They stay on this phone.",
        Modifier.fillMaxSize().safeDrawingPadding(),
    ) {
        Button(
            onClick = {
                if (blocked) {
                    activity.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)),
                    )
                } else {
                    onAsk()
                }
            },
        ) { Text(if (blocked) "Open settings" else "Allow photos") }
        TextButton(onClick = onOpenCamera) { Text("Go to the camera") }
    }
}

@Composable
private fun Browser(
    model: GalleryViewModel,
    search: PhotoSearch,
    onChooseMore: (() -> Unit)?,
    onOpenCamera: () -> Unit,
    onEdit: (MediaItem) -> Unit,
    onCutOut: (MediaItem) -> Unit,
    show: Uri?,
    onShown: () -> Unit,
    extraMenu: Map<String, () -> Unit>,
    isHome: Boolean,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? ComponentActivity
    val library by model.library.collectAsStateWithLifecycle()
    val place = model.place
    val query = model.query
    var picked by remember(place, query == null) { mutableStateOf(emptySet<Long>()) }
    val grids = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    // What to do once the user has read what private means, or that a copy will not be private.
    var explainPrivate by remember { mutableStateOf<(() -> Unit)?>(null) }
    var explainCopies by remember { mutableStateOf<(() -> Unit)?>(null) }
    val current = library
    val status by search.state.collectAsStateWithLifecycle(null)
    // Results follow the words, the library and, in steps, the photos looked at so far. The last step may be a small one.
    val allRead = status?.let { it.read == it.total }
    val found by produceState<List<MediaItem>?>(null, current, query, status?.isOn, (status?.read ?: 0) / 20, allRead) {
        value = if (current == null || query == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                findItems(current.items, query, DetailMatcher(ZoneId.systemDefault(), Locale.getDefault()), search::find)
            }
        }
    }
    val inPlace = remember(current, place) { current?.itemsIn(place).orEmpty() }
    val items = if (query == null) inPlace else found.orEmpty()
    // A picked photo can disappear, for example when another app deletes it.
    val selected = remember(items, picked) { if (picked.isEmpty()) emptyList() else items.filter { it.id in picked } }
    LaunchedEffect(show, items) {
        // A copy saved from an album or a search may not belong there. Then the original stays open.
        val id = show?.let(ContentUris::parseId)
        if (id != null && items.any { it.id == id }) {
            model.viewing = id
            onShown()
        }
    }
    val selection = remember(selected) { selected.mapTo(HashSet()) { it.id } }

    val isSearching = query != null && status?.isOn == true
    LaunchedEffect(current, isSearching, lifecycle) {
        if (current == null) return@LaunchedEffect
        // First, so that search never reads a folder that is off, and forgets one that was just made private.
        search.limitTo(current.shownFolders)
        if (isSearching) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { search.update() }
    }

    val open: (Place) -> Unit = {
        if (it == Place.Private && activity != null) askWhoItIs(activity) { model.unlock(activity) } else model.place = it
    }
    val goUp: () -> Unit = {
        when (place) {
            Place.Private -> model.lock()
            is Place.PrivateFolder, Place.PrivateTrash -> model.place = Place.Private
            else -> model.place = Place.All
        }
    }
    val makePrivate: (Long) -> Unit = { folder ->
        val hide: () -> Unit = {
            model.makePrivate(folder, true)
            if (place is Place.Folder) model.place = Place.All
        }
        if (current?.settings?.knowsPrivate == true) hide() else explainPrivate = hide
    }

    val isAtTop = place == Place.All && model.tab == Tab.PHOTOS
    BackHandler(!isHome || selection.isNotEmpty() || query != null || !isAtTop) {
        when {
            selection.isNotEmpty() -> picked = emptySet()
            query != null -> model.query = null
            place != Place.All -> goUp()
            model.tab != Tab.PHOTOS -> model.tab = Tab.PHOTOS
            else -> onOpenCamera()
        }
    }

    val showBar = selection.isNotEmpty() || (place == Place.All && query == null)
    // Photos scroll on under the bar at the bottom. This is the room that the last of them need to come out from under it.
    val bottom = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding() + if (showBar) BOTTOM_BAR else 0.dp

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // The viewer covers this, so screen readers should not find it underneath.
        val covered = if (model.viewing != null) Modifier.clearAndSetSemantics { } else Modifier
        val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        Column(Modifier.fillMaxSize().windowInsetsPadding(sides).then(covered)) {
            if (selection.isNotEmpty()) {
                SelectionBar(selected.size) { picked = emptySet() }
            } else if (query != null) {
                SearchBar(query, { model.query = it }, onClose = { model.query = null })
                status?.let { SearchStatus(it, query.isEmpty(), search::turnOn, onTurnOff = { scope.launch { search.turnOff() } }) }
            } else {
                TitleBar(model, place, current, items, onChooseMore, extraMenu, goUp, makePrivate)
            }
            if (onChooseMore != null && isAtTop && query == null) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Darkloom can see only the photos you chose.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onChooseMore) { Text("Choose more") }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    current == null || (query != null && found == null) -> CircularProgressIndicator()
                    query != null && items.isEmpty() -> NothingFound(query, Modifier.padding(bottom = bottom))
                    query == null && place == Place.All && model.tab == Tab.ALBUMS ->
                        AlbumGrid(current, model.pictures, bottom, open)
                    query == null && place == Place.All && model.tab == Tab.FOLDERS ->
                        FolderGrid(current, model.pictures, bottom, model::passOver, open)
                    query == null && place == Place.ChooseFolders -> ChooseFolders(
                        current, bottom, onUse = { folder, use -> model.use(folder.id, use) }, onMakePrivate = { makePrivate(it.id) },
                    )
                    query == null && place == Place.Private -> PrivateGrid(
                        current, model.pictures, privateNote(context, isEmpty = current.settings.private.isEmpty()), bottom, open,
                    )
                    items.isEmpty() -> EmptyState(emptyIcon(place), emptyText(place), Modifier.padding(bottom = bottom))
                    else -> grids.SaveableStateProvider(if (query == null) place.toString() else "search $query") {
                        MediaGrid(
                            items, model.pictures, selection, bottom, playing = model.viewing == null, place.isPrivate,
                            onOpen = { model.viewing = it.id },
                            onToggle = { picked = if (it.id in picked) picked - it.id else picked + it.id },
                        )
                    }
                }
            }
        }
        if (showBar) {
            BottomBar(Modifier.align(Alignment.BottomCenter).then(covered)) {
                if (selection.isNotEmpty()) {
                    Row(
                        Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 20.dp, vertical = 2.dp),
                    ) { ItemActions(model, place, selected, current, onDone = { picked = emptySet() }) }
                } else {
                    PillSwitch(
                        Tab.entries.map { it.title }, model.tab.ordinal,
                        colour = MaterialTheme.colorScheme.surfaceContainerHigh,
                        gap = 12.dp,
                    ) { model.tab = Tab.entries[it] }
                    RoundButton(
                        R.drawable.gallery_camera, "Open camera", Modifier.padding(start = 12.dp),
                        colour = MaterialTheme.colorScheme.surfaceContainerHigh, onClick = onOpenCamera,
                    )
                }
            }
        }
        model.viewing?.let { id ->
            key(id) {
                Viewer(
                    model, place, items,
                    // A search that is still running has found nothing yet, which must not close the viewer.
                    current.takeIf { query == null || found != null },
                    startId = id,
                    onEdit = { if (place.isPrivate) explainCopies = { onEdit(it) } else onEdit(it) },
                    onCutOut = { if (place.isPrivate) explainCopies = { onCutOut(it) } else onCutOut(it) },
                    onClose = {
                        model.viewing = null
                        // A copy that does not belong here must not open by itself later, in a place where it does.
                        onShown()
                    },
                )
            }
        }
    }
    explainPrivate?.let { AboutPrivate(onDismiss = { explainPrivate = null }, onConfirm = it) }
    explainCopies?.let { AboutCopies(onDismiss = { explainCopies = null }, onConfirm = it) }
}

private val BOTTOM_BAR = 88.dp

/** Holds the controls that float over the photos, and darkens the photos behind them. */
@Composable
private fun BottomBar(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    val background = MaterialTheme.colorScheme.background
    Row(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, background.copy(alpha = 0.9f))))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(start = 12.dp, end = 12.dp, top = 24.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

private fun emptyIcon(place: Place) = when (place) {
    Place.Favourites -> R.drawable.gallery_favourite_off
    Place.Trash, Place.PrivateTrash -> R.drawable.gallery_delete
    else -> R.drawable.gallery_album
}

private fun emptyText(place: Place) = when (place) {
    Place.All -> "No photos or videos from the camera yet. Under Folders you can add other pictures."
    Place.Favourites -> "Photos you mark with a heart appear here"
    Place.Trash, Place.PrivateTrash -> "The trash is empty"
    is Place.Folder, is Place.PrivateFolder, Place.Private, Place.ChooseFolders -> "This folder is empty"
    is Place.UserAlbum -> "This album is empty. Press and hold photos to select them, then add them here."
}

@Composable
private fun TitleBar(
    model: GalleryViewModel,
    place: Place,
    library: Library?,
    items: List<MediaItem>,
    onChooseMore: (() -> Unit)?,
    extraMenu: Map<String, () -> Unit>,
    onBack: () -> Unit,
    onMakePrivate: (Long) -> Unit,
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val title = when (place) {
        Place.All -> model.tab.title
        Place.Favourites -> "Favourites"
        Place.Trash, Place.PrivateTrash -> "Trash"
        Place.ChooseFolders -> "Choose folders"
        Place.Private -> "Private"
        is Place.Folder -> library?.folderName(place.id) ?: "Folder"
        is Place.PrivateFolder -> library?.folderName(place.id) ?: "Folder"
        is Place.UserAlbum -> library?.albumNames?.get(place.id) ?: "Album"
    }
    val actions = buildMap<String, () -> Unit> {
        when (place) {
            Place.All -> {
                put("New album") { creating = true }
                put("Choose folders") { model.place = Place.ChooseFolders }
                onChooseMore?.let { put("Choose photos Darkloom can see", it) }
                if (!MediaStore.canManageMedia(context)) {
                    put("Stop asking before each change") {
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.fromParts("package", context.packageName, null)),
                        )
                    }
                }
                putAll(extraMenu)
            }
            Place.Trash, Place.PrivateTrash -> if (items.isNotEmpty()) {
                put("Restore everything") { model.restore(items) }
                put("Empty trash") { model.deleteForGood(items) }
            }
            is Place.Folder -> library?.onPhone?.find { it.id == place.id }?.let { folder ->
                if (library.settings.useOf(folder) == FolderUse.TIMELINE) {
                    put("Leave out of the timeline") { model.use(folder.id, FolderUse.FOLDERS) }
                } else {
                    put("Show in the timeline") { model.use(folder.id, FolderUse.TIMELINE) }
                }
                put("Remove folder, keep files") {
                    model.use(folder.id, FolderUse.OFF)
                    model.place = Place.All
                }
            }
            is Place.UserAlbum -> {
                put("Rename album") { renaming = true }
                put("Delete album, keep photos") {
                    model.deleteAlbum(place.id)
                    model.place = Place.All
                }
            }
            else -> Unit
        }
    }
    Row(Modifier.fillMaxWidth().padding(4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (place != Place.All) RoundButton(R.drawable.gallery_back, "Back", onClick = onBack)
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = 12.dp),
            style = if (place == Place.All) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (place == Place.All) {
            RoundButton(R.drawable.gallery_search, "Search") { model.query = "" }
        }
        when (place) {
            is Place.Folder -> RoundButton(R.drawable.gallery_lock, "Make private") { onMakePrivate(place.id) }
            is Place.PrivateFolder -> RoundButton(R.drawable.gallery_unlock, "Stop hiding this folder") {
                model.makePrivate(place.id, false)
                model.place = Place.Private
            }
            Place.Private -> RoundButton(R.drawable.gallery_lock, "Lock now") { model.lock() }
            else -> Unit
        }
        if (actions.isNotEmpty()) {
            Box {
                RoundButton(R.drawable.gallery_more, "More") { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    for ((name, action) in actions) {
                        DropdownMenuItem(
                            text = { Text(name) },
                            onClick = {
                                menu = false
                                action()
                            },
                        )
                    }
                }
            }
        }
    }
    if (creating) {
        NameDialog("New album", "", { creating = false }) { model.createAlbum(it, emptyList()) }
    }
    if (renaming && place is Place.UserAlbum) {
        NameDialog("Rename album", title, { renaming = false }) { model.renameAlbum(place.id, it) }
    }
}

@Composable
private fun SelectionBar(count: Int, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(R.drawable.gallery_close, "Cancel selection", onClick = onClear)
        Text("$count selected", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleLarge)
    }
}

/** The buttons for a selection in the grid or for the one photo in the viewer. */
@Composable
internal fun RowScope.ItemActions(
    model: GalleryViewModel,
    place: Place,
    items: List<MediaItem>,
    library: Library?,
    onEdit: ((MediaItem) -> Unit)? = null,
    onCutOut: ((MediaItem) -> Unit)? = null,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val some = items.isNotEmpty()
    val each = Modifier.weight(1f)
    if (place.isTrash) {
        ToolButton(R.drawable.gallery_restore, "Restore", each, enabled = some) { model.restore(items, onDone) }
        ToolButton(R.drawable.gallery_delete, "Delete", each, "Delete for good", some) { model.deleteForGood(items, onDone) }
        return
    }
    ToolButton(R.drawable.gallery_share, "Share", each, enabled = some && items.size <= SHARE_LIMIT) { share(context, items) }
    val single = items.singleOrNull()
    if (onEdit != null && single != null && single.canEdit) {
        ToolButton(R.drawable.gallery_edit, "Edit", each) { onEdit(single) }
    }
    if (onCutOut != null && single != null && !single.isVideo) {
        ToolButton(R.drawable.gallery_cut_out, "Cut out", each, "Cut out subject") { onCutOut(single) }
    }
    val favourite = some && items.all { it.isFavourite }
    ToolButton(
        if (favourite) R.drawable.gallery_favourite else R.drawable.gallery_favourite_off, "Favourite", each,
        if (favourite) "Remove from favourites" else "Add to favourites", some, isOn = favourite,
    ) { model.favourite(items, !favourite, onDone) }
    // Albums are open to everyone.
    if (!place.isPrivate) ToolButton(R.drawable.gallery_add, "Album", each, "Add to album", some) { adding = true }
    if (place is Place.UserAlbum) {
        ToolButton(R.drawable.gallery_close, "Remove", each, "Remove from this album", some) {
            model.removeFromAlbum(place.id, items)
            onDone()
        }
    }
    ToolButton(R.drawable.gallery_delete, "Trash", each, "Move to trash", some) { model.trash(items, onDone) }
    if (adding) {
        AddToAlbumDialog(
            library?.albumNames.orEmpty(),
            onDismiss = { adding = false },
            onPick = {
                model.addToAlbum(it, items)
                onDone()
            },
            onCreate = {
                model.createAlbum(it, items)
                onDone()
            },
        )
    }
}

/** Editing would keep only the first picture of an animation. */
private val MediaItem.canEdit get() = mimeType != "image/gif"

/** Android passes shared items in one message, which has a size limit. */
private const val SHARE_LIMIT = 500

private fun share(context: Context, items: List<MediaItem>) {
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = when {
            items.size == 1 -> items[0].mimeType
            items.none { it.isVideo } -> "image/*"
            items.all { it.isVideo } -> "video/*"
            else -> "*/*"
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (items.size == 1) {
            action = Intent.ACTION_SEND
            putExtra(Intent.EXTRA_STREAM, items[0].uri)
        } else {
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, items.mapTo(ArrayList()) { it.uri })
        }
    }
    // Lets Android's share sheet read the files too, so it can show them.
    send.clipData = ClipData.newUri(context.contentResolver, null, items[0].uri).apply {
        for (item in items.drop(1)) addItem(ClipData.Item(item.uri))
    }
    context.startActivity(Intent.createChooser(send, null))
}
