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
import app.darkloom.camera.CameraScreen
import app.darkloom.camera.RecordingState
import app.darkloom.design.DarkloomTheme

@SuppressLint("StaticFieldLeak") // It holds the application, not a screen.
private var camera: CameraModel? = null

/** One for both activities, because only one can have the phone's camera. Use it on the main thread. */
internal fun sharedCamera(context: Context) =
    camera ?: CameraModel(context.applicationContext).also { camera = it }

/** The camera over the lock screen, and nothing else of the app. Everything beyond it asks to unlock the phone first. */
class LockScreenCamera : ComponentActivity() {
    private val model by lazy { sharedCamera(this) }
    private var isUnlocking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        // Android cannot ask for it over the lock screen.
        if (!model.isAllowed(Manifest.permission.CAMERA)) return unlock(Intent.ACTION_MAIN)
        if (savedInstanceState == null) model.switchMode(CameraMode.PHOTO)
        setContent {
            DarkloomTheme {
                CameraScreen(model, onOpenGallery = { unlock(MainActivity.OPEN_GALLERY) }, overLockScreen = true)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.switchMode(CameraMode.PHOTO)
    }

    /** Opens the app itself once the phone is unlocked. */
    private fun unlock(action: String) {
        val open = Intent(this, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) {
            startActivity(open)
            finish()
            return
        }
        isUnlocking = true
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                startActivity(open)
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
