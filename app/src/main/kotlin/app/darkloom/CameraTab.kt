package app.darkloom

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.darkloom.core.Look
import app.darkloom.engine.FrameStats
import app.darkloom.engine.LookCameraEffect
import kotlinx.coroutines.awaitCancellation

@Composable
fun CameraTab(look: Look) {
    val context = LocalContext.current
    var allowed by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
    }
    if (allowed) {
        LiveCamera(look)
    } else {
        Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
    }
}

@Composable
private fun LiveCamera(look: Look) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val currentLook by rememberUpdatedState(look)
    var surface by remember { mutableStateOf<SurfaceRequest?>(null) }
    var stats by remember { mutableStateOf<FrameStats?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(owner) {
        val provider = ProcessCameraProvider.awaitInstance(context)
        val effect = LookCameraEffect(
            look = { currentLook },
            onFrameStats = { stats = it },
            onError = { problem = it.message },
        )
        try {
            val preview = Preview.Builder().build().apply { setSurfaceProvider { surface = it } }
            val group = UseCaseGroup.Builder().addUseCase(preview).addEffect(effect).build()
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
            awaitCancellation()
        } catch (e: IllegalArgumentException) {
            problem = "No usable back camera: ${e.message}"
        } finally {
            provider.unbindAll()
            effect.close()
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        surface?.let { CameraXViewfinder(surfaceRequest = it, modifier = Modifier.fillMaxSize()) }
        val text = problem ?: stats?.let {
            "%.0f fps, %.1f ms per frame, longest gap %.0f ms".format(it.fps, it.renderMs, it.longestGapMs)
        }
        if (text != null) Text(text, Modifier.align(Alignment.TopCenter).padding(12.dp))
    }
}
