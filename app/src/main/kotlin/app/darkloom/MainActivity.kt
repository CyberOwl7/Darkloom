package app.darkloom

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.darkloom.camera.CameraMode
import app.darkloom.camera.CameraScreen
import app.darkloom.camera.RecordingState
import app.darkloom.cutout.CutOutScreen
import app.darkloom.design.DarkloomTheme
import app.darkloom.eraser.EraserModel
import app.darkloom.gallery.GalleryScreen
import app.darkloom.gallery.PhotoSearch
import app.darkloom.gallery.uri
import app.darkloom.photoeditor.Eraser
import app.darkloom.photoeditor.PhotoEditorScreen
import app.darkloom.search.PhotoIndex
import app.darkloom.updater.UpdateDialog
import app.darkloom.updater.UpdateModel
import app.darkloom.video.VideoEditorScreen
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    /** The screen that whoever opened the app asked for. */
    private var wanted by mutableStateOf<Screen?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the clock and icons must be light even when the phone uses the light theme.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        if (savedInstanceState == null) follow(intent)
        setContent {
            DarkloomTheme {
                Surface(Modifier.fillMaxSize()) { Darkloom(wanted, onShown = { wanted = null }) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

<<<<<<< HEAD
    private fun follow(intent: Intent) {
        when (intent.action) {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> {
                sharedCamera(this).switchMode(CameraMode.PHOTO)
                wanted = Screen.CAMERA
            }
            OPEN_GALLERY -> wanted = Screen.GALLERY
        }
    }

    companion object {
        const val OPEN_GALLERY = "app.darkloom.OPEN_GALLERY"
=======
    /** Each of the app's two icons opens its own part. */
    private fun follow(intent: Intent) {
        when {
            intent.component?.className == GALLERY_ICON -> wanted = Screen.GALLERY
            intent.action == Intent.ACTION_MAIN -> wanted = Screen.CAMERA
        }
    }

    private companion object {
        const val GALLERY_ICON = "app.darkloom.Gallery"
>>>>>>> origin/main
    }
}

private enum class Screen { CAMERA, GALLERY, PHOTO_EDITOR, VIDEO_EDITOR, CUT_OUT, ENGINE_TEST }

/** Joins the parts of the app, which do not know about each other. */
@Composable
private fun Darkloom(wanted: Screen?, onShown: () -> Unit) {
    val context = LocalContext.current
    val camera = remember { sharedCamera(context) }
    val search = remember { InsidePhotos(PhotoIndex.get(context)) }
    val eraser = remember { Eraser { picture, hole -> EraserModel.fill(context.assets, picture, hole) } }
    val updates = viewModel<UpdateModel>()
    var screen by rememberSaveable { mutableStateOf(Screen.CAMERA) }
    var editing by rememberSaveable { mutableStateOf<Uri?>(null) }
    var cutting by rememberSaveable { mutableStateOf<Uri?>(null) }
    var saved by rememberSaveable { mutableStateOf<Uri?>(null) }
<<<<<<< HEAD
    LaunchedEffect(wanted) {
        if (wanted == null) return@LaunchedEffect
        // An editor stays open, because it may hold work that is not saved yet.
        if (screen == Screen.CAMERA || screen == Screen.GALLERY) screen = wanted
=======
    // Whether the user came to browse, and not by way of the camera.
    var isBrowsing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(wanted) {
        if (wanted == null) return@LaunchedEffect
        // An editor stays open, because it may hold work that is not saved yet, and so does a camera that is recording.
        val isFree = screen == Screen.GALLERY || screen == Screen.CAMERA && camera.recordingState == RecordingState.IDLE
        if (isFree) {
            screen = wanted
            isBrowsing = wanted == Screen.GALLERY
        }
>>>>>>> origin/main
        onShown()
    }
    when (screen) {
        Screen.CAMERA -> CameraScreen(camera, onOpenGallery = {
            isBrowsing = false
            screen = Screen.GALLERY
        })
        Screen.GALLERY -> {
            GalleryScreen(
                search = search,
                onOpenCamera = { screen = Screen.CAMERA },
                isHome = isBrowsing,
                onEdit = {
                    editing = it.uri
                    saved = null
                    screen = if (it.isVideo) Screen.VIDEO_EDITOR else Screen.PHOTO_EDITOR
                },
                onCutOut = {
                    cutting = it.uri
                    screen = Screen.CUT_OUT
                },
                show = saved,
                onShown = { saved = null },
                extraMenu = buildMap {
                    if (BuildConfig.UPDATE_URL.isNotEmpty()) {
                        put("Check for updates") { updates.check(BuildConfig.UPDATE_URL) }
                    }
                    put("Engine test") { screen = Screen.ENGINE_TEST }
                },
            )
            // Not over the camera, where a message could cost the user a shot.
            if (BuildConfig.UPDATE_URL.isNotEmpty()) {
                LaunchedEffect(Unit) { updates.checkQuietly(BuildConfig.UPDATE_URL) }
                UpdateDialog(updates)
            }
        }
        Screen.PHOTO_EDITOR -> editing?.let {
            PhotoEditorScreen(
                it, eraser,
                onClose = { screen = Screen.GALLERY },
                onSaved = { copy ->
                    saved = copy
                    screen = Screen.GALLERY
                },
            )
        }
        Screen.VIDEO_EDITOR -> editing?.let { VideoEditorScreen(it, onClose = { screen = Screen.GALLERY }) }
        Screen.CUT_OUT -> cutting?.let { CutOutScreen(it, onClose = { screen = Screen.GALLERY }) }
        Screen.ENGINE_TEST -> {
            BackHandler { screen = Screen.GALLERY }
            EngineLab()
        }
    }
}

/** Lets the gallery search what the index has read. */
private class InsidePhotos(private val index: PhotoIndex) : PhotoSearch {
    override val state = index.state.map { PhotoSearch.State(it.isOn, it.read, it.total) }
    override fun turnOn() = index.turnOn()
    override suspend fun turnOff() = index.turnOff()
    override suspend fun limitTo(folders: Set<Long>) = index.limitTo(folders)
    override suspend fun update() = index.update()
    override suspend fun find(word: String) = index.find(word)
}
