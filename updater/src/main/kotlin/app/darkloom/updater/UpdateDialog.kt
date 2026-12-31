package app.darkloom.updater

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Shows what the updater is doing, or nothing when it has nothing to say. */
@Composable
fun UpdateDialog(model: UpdateModel) {
    val context = LocalContext.current
    when (val state = model.state) {
        UpdateState.Idle -> Unit
        UpdateState.Checking -> Message("Checking for updates", "Cancel", model::dismiss) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        UpdateState.UpToDate -> Message("Darkloom is up to date", "OK", model::dismiss)
        is UpdateState.Available -> Message(
            "Darkloom ${state.update.versionName} is ready",
            "Later",
            model::dismiss,
            confirm = { TextButton(onClick = { model.install(state.update) }) { Text("Update") } },
        ) {
            val size = Formatter.formatShortFileSize(context, state.update.size)
            Text("The download is $size. Darkloom closes to finish the update. Your photos and albums stay as they are.")
        }
        // A tap outside should not throw away a download.
        is UpdateState.Downloading -> Message("Downloading the update", "Cancel", model::dismiss, onTapOutside = {}) {
            LinearProgressIndicator(progress = { state.progress }, Modifier.fillMaxWidth())
        }
        UpdateState.Installing -> Message("Installing the update", "Close", model::dismiss) {
            Text("Android asks you to confirm. The first time, it also asks you to let Darkloom install apps.")
        }
        is UpdateState.Failed -> Message("Update problem", "OK", model::dismiss) { Text(state.message) }
    }
}

@Composable
private fun Message(
    title: String,
    dismissLabel: String,
    onDismiss: () -> Unit,
    onTapOutside: () -> Unit = onDismiss,
    confirm: @Composable () -> Unit = {},
    body: (@Composable () -> Unit)? = null,
) = AlertDialog(
    onDismissRequest = onTapOutside,
    title = { Text(title) },
    text = body?.let { { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { it() } } },
    confirmButton = confirm,
    dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel) } },
)
