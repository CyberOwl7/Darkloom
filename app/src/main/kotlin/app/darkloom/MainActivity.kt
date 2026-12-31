package app.darkloom

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.darkloom.camera.CameraModel
import app.darkloom.camera.CameraScreen
import app.darkloom.gallery.GalleryScreen
import app.darkloom.gallery.uri
import app.darkloom.photoeditor.PhotoEditorScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the clock and icons must be light even when the phone uses the light theme.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { Darkloom() }
            }
        }
    }
}

private enum class Screen { CAMERA, GALLERY, PHOTO_EDITOR, ENGINE_TEST }

/** Joins the parts of the app, which do not know about each other. */
@Composable
private fun Darkloom() {
    val context = LocalContext.current
    val camera = remember { CameraModel(context.applicationContext) }
    var screen by rememberSaveable { mutableStateOf(Screen.CAMERA) }
    var editing by rememberSaveable { mutableStateOf<Uri?>(null) }
    when (screen) {
        Screen.CAMERA -> CameraScreen(camera, onOpenGallery = { screen = Screen.GALLERY })
        Screen.GALLERY -> GalleryScreen(
            onOpenCamera = { screen = Screen.CAMERA },
            onEdit = {
                editing = it.uri
                screen = Screen.PHOTO_EDITOR
            },
            extraMenu = mapOf("Engine test" to { screen = Screen.ENGINE_TEST }),
        )
        Screen.PHOTO_EDITOR -> editing?.let { PhotoEditorScreen(it, onClose = { screen = Screen.GALLERY }) }
        Screen.ENGINE_TEST -> {
            BackHandler { screen = Screen.GALLERY }
            EngineLab()
        }
    }
}
