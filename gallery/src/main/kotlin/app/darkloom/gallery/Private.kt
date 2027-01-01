package app.darkloom.gallery

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

private fun hasScreenLock(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

/** Asks for the fingerprint, face or screen lock. A phone without a screen lock has nothing to ask for. */
internal fun askWhoItIs(activity: ComponentActivity, onKnown: () -> Unit) {
    if (!hasScreenLock(activity)) return onKnown()
    BiometricPrompt.Builder(activity)
        .setTitle("Open private folders")
        .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
        .build()
        .authenticate(
            CancellationSignal(),
            activity.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onKnown()
            },
        )
}

/**
 * Keeps private photos out of screenshots and the list of recent apps, and calls [onLeave] when the user leaves the app.
 * Android takes the picture for that list after the app has stopped, so the guard stays until the user is back.
 */
internal class ScreenGuard(private val activity: ComponentActivity, private val onLeave: () -> Unit) : DefaultLifecycleObserver {
    private var hasLeft = false

    init {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        activity.lifecycle.addObserver(this)
    }

    override fun onStop(owner: LifecycleOwner) {
        hasLeft = true
        onLeave()
    }

    override fun onStart(owner: LifecycleOwner) {
        if (hasLeft) end()
    }

    fun end() {
        activity.lifecycle.removeObserver(this)
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}

private const val LIMITS =
    "The files stay where they are and are not encrypted, so other gallery apps and file managers can still show them."

/** What the screen with the private folders says about them. */
internal fun privateNote(context: Context, isEmpty: Boolean): String = listOfNotNull(
    if (isEmpty) "No folder is private yet. Open a folder and tap its lock to hide it here." else "Hidden only inside Darkloom.",
    LIMITS,
    "This phone has no screen lock, so anyone holding it can open this screen.".takeIf { !hasScreenLock(context) },
).joinToString(" ")

/** Shown once, before the first folder becomes private. */
@Composable
internal fun AboutPrivate(onDismiss: () -> Unit, onConfirm: () -> Unit) = Question(
    "Make this folder private?",
    "It disappears from the timeline, albums and search in Darkloom. Under Folders > Private you can see it again after " +
        "using your fingerprint or screen lock.\n\n$LIMITS",
    "Make private", onDismiss, onConfirm,
)

/** An edited copy of a private photo is an ordinary photo. */
@Composable
internal fun AboutCopies(onDismiss: () -> Unit, onConfirm: () -> Unit) = Question(
    "The copy will not be private",
    "What you save is a new file outside this folder, so it shows among your other photos. The original stays private.",
    "Continue", onDismiss, onConfirm,
)

@Composable
private fun Question(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
