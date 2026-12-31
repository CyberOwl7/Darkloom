package app.darkloom

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import app.darkloom.core.Look
import app.darkloom.engine.LookVideoEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@OptIn(UnstableApi::class)
@Composable
fun VideoTab(look: Look) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentLook by rememberUpdatedState(look)
    var uri by remember { mutableStateOf<Uri?>(null) }
    var status by remember { mutableStateOf("") }
    var exporting by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { if (it != null) uri = it }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setVideoEffects(listOf(LookVideoEffect { currentLook }))
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(uri) {
        uri?.let {
            player.setMediaItem(MediaItem.fromUri(it))
            player.prepare()
            player.play()
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (uri != null) {
            AndroidView(
                factory = { PlayerView(it).apply { this.player = player } },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
        Row {
            Button(onClick = { picker.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) }) {
                Text("Choose video")
            }
            TextButton(
                enabled = uri != null && !exporting,
                onClick = {
                    val picked = uri ?: return@TextButton
                    scope.launch {
                        exporting = true
                        player.pause()
                        status = "Exporting"
                        status = try {
                            export(context, picked, look)
                            "Saved to Movies/Darkloom"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "Failed: ${e.message}"
                        } finally {
                            exporting = false
                        }
                    }
                },
            ) { Text("Export copy") }
        }
        Text(status)
    }
}

@OptIn(UnstableApi::class)
private suspend fun export(context: Context, source: Uri, look: Look) {
    val file = File(context.cacheDir, "export-${System.currentTimeMillis()}.mp4")
    try {
        suspendCancellableCoroutine { done ->
            val transformer = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) =
                        done.resume(Unit)

                    override fun onError(
                        composition: Composition,
                        result: ExportResult,
                        exception: ExportException,
                    ) = done.resumeWithException(exception)
                })
                .build()
            transformer.start(
                EditedMediaItem.Builder(MediaItem.fromUri(source))
                    .setEffects(Effects(emptyList(), listOf(LookVideoEffect(look))))
                    .build(),
                file.path,
            )
            // Leaving the screen cancels on the main thread, which Transformer requires.
            done.invokeOnCancellation { transformer.cancel() }
        }
        withContext(Dispatchers.IO) { publish(context, file) }
    } finally {
        file.delete()
    }
}

private fun publish(context: Context, file: File) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "Darkloom_${System.currentTimeMillis()}.mp4")
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Darkloom")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val target = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(target)).use { out -> file.inputStream().use { it.copyTo(out) } }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(target, values, null, null)
    } catch (e: Exception) {
        resolver.delete(target, null, null)
        throw e
    }
}
