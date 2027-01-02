package app.darkloom

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.darkloom.camera.CameraModel
import app.darkloom.camera.CameraScreen
import app.darkloom.camera.ControlRow
import app.darkloom.camera.ControlSwitch
import app.darkloom.camera.FrameReader
import app.darkloom.codes.CodeInView
import app.darkloom.codes.CodeModel
import app.darkloom.codes.CodeSheets
import app.darkloom.engine.LivePicture

@SuppressLint("StaticFieldLeak") // It holds the application, not a screen.
private var codes: CodeModel? = null

/** One for both cameras, as [sharedCamera] is. Use it on the main thread. */
internal fun sharedCodes(context: Context) = codes ?: CodeModel(context.applicationContext).also { codes = it }

/** Lets the camera look for QR codes. */
internal class CodeFrames(private val codes: CodeModel) : FrameReader {
    override val isOn get() = codes.isOn
    override fun read(picture: LivePicture) = codes.read(picture)
}

/** The camera screen with the QR reader in it. [onOpen] opens what a code leads to. */
@Composable
internal fun CameraWithCodes(
    model: CameraModel, onOpenGallery: () -> Unit, overLockScreen: Boolean = false, onOpen: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val codes = remember { sharedCodes(context) }
    val rows = listOf(
        ControlRow(
            "QR codes",
            buildList {
                add(ControlSwitch("Read", codes.isOn) { codes.turnOn(!codes.isOn) })
                add(ControlSwitch("Check links first", codes.checksLinks) { codes.checkLinks(!codes.checksLinks) })
                add(ControlSwitch("Keep history", codes.keepsHistory) { codes.keepHistory(!codes.keepsHistory) })
                // Whoever holds a locked phone may be someone else.
                if (codes.hasHistory && !overLockScreen) add(ControlSwitch("Show history", false) { codes.showsHistory = true })
            },
        ),
    )
    CameraScreen(model, onOpenGallery, overLockScreen, rows) { CodeInView(codes, onOpen) }
    CodeSheets(codes, onOpen, showsHistory = !overLockScreen)
}

internal fun Context.openOutside(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "No app on this phone can open this", Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        // An app can offer a link and still refuse to be opened by others.
        Toast.makeText(this, "The app for this does not let Darkloom open it", Toast.LENGTH_LONG).show()
    }
}
