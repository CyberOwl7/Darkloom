package app.darkloom

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.darkloom.camera.tuningOfThisPhone
import app.darkloom.engine.PathCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Measures on this phone's own GPU and video encoder what the automated tests check. */
@Composable
fun CheckTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var report by remember {
        mutableStateOf("Runs a colour chart through the photo, camera and video paths and compares the results.")
    }
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(report)
        Button(
            enabled = !running,
            onClick = {
                scope.launch {
                    running = true
                    report = "Checking"
                    report = try {
                        val r = withContext(Dispatchers.Default) { PathCheck(context).run() }
                        """
                        ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE}
                        Camera settings: ${tuningOfThisPhone().phone?.let { "tuned for the $it" } ?: "general"}
                        ${if (r.passed) "All three paths match" else "The paths do not match"}
                        Largest colour error out of 255:
                        Photo ${r.photo} (limit ${PathCheck.PHOTO_LIMIT})
                        Camera ${r.camera} (limit ${PathCheck.CAMERA_LIMIT})
                        Video ${r.video} (limit ${PathCheck.VIDEO_LIMIT})
                        """.trimIndent()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        "The check failed: ${e.message}"
                    }
                    running = false
                }
            },
        ) { Text("Run check") }
    }
}
