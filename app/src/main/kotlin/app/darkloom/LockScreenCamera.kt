package app.darkloom

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.darkloom.camera.CameraMode
import app.darkloom.camera.CameraModel
import app.darkloom.camera.RecordingState
import app.darkloom.design.DarkloomTheme

@SuppressLint("StaticFieldLeak") // It holds the application, not a screen.
private var camera: CameraModel? = null

/** One for both activities, because only one can have the phone's camera. Use it on the main thread. */
internal fun sharedCamera(context: Context) =
    camera ?: CameraModel(context.applicationContext).also {
        it.reader = CodeFrames(sharedCodes(context))
        camera = it
    }

/** The camera over the lock screen, and nothing else of the app. Everything beyond it asks to unlock the phone first. */
class LockScreenCamera : ComponentActivity() {
    private val model by lazy { sharedCamera(this) }
    private var isUnlocking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // Android cannot ask for it over the lock screen.
        if (!model.isAllowed(Manifest.permission.CAMERA)) return unlock(ownScreen(Intent.ACTION_MAIN))
        if (savedInstanceState == null) model.switchMode(CameraMode.PHOTO)
        // What was scanned before is not for whoever holds the phone now.
        if (savedInstanceState == null) sharedCodes(this).close()
        setContent {
            DarkloomTheme {
                CameraWithCodes(
                    model, onOpenGallery = { unlock(ownScreen(MainActivity.OPEN_GALLERY)) }, overLockScreen = true,
                    onOpen = { unlock(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.switchMode(CameraMode.PHOTO)
    }

    private fun ownScreen(action: String) =
        Intent(this, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens the app itself, or what a code leads to, once the phone is unlocked. */
    private fun unlock(open: Intent) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) {
            openOutside(open)
            finish()
            return
        }
        isUnlocking = true
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                openOutside(open)
                finish()
            }

            override fun onDismissCancelled() {
                isUnlocking = false
                // Without permission there is no camera to go back to.
                if (!model.isAllowed(Manifest.permission.CAMERA)) finish()
            }

            override fun onDismissError() = onDismissCancelled()
        })
    }

    override fun onStop() {
        super.onStop()
        // Otherwise the phone would wake up in the camera. Closing it now would lose a photo or end a recording.
        if (!isUnlocking && !model.takingPhoto && model.recordingState == RecordingState.IDLE) finish()
    }
}
