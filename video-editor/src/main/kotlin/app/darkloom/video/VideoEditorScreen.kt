package app.darkloom.video

import android.net.Uri
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect

/** Edits the video at [uri]. The original never changes: the edit is saved on its own and exported as a copy. */
@Composable
fun VideoEditorScreen(uri: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    val model = remember(uri) { VideoEditorModel(context, uri) }
    DisposableEffect(model) { onDispose { model.close() } }
    LifecycleStartEffect(model) {
        onStopOrDispose {
            model.pause()
            model.saveNow()
        }
    }
    val exporting = model.exportProgress != null
    // The first press of Back asks nothing and loses nothing: the edit is saved. During an export it does nothing.
    BackHandler { if (!exporting) onClose() }
    KeepScreenOn(exporting || model.playing)

    val history = model.history
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        when {
            model.failed -> Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("This phone cannot open this video for editing.", textAlign = TextAlign.Center)
                Button(onClick = onClose) { Text("Back") }
            }
            history == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> Editor(model, history, onClose)
        }
    }
    model.exportProgress?.let { ExportDialog(it, onCancel = model::cancelExport) }
    model.message?.let {
        AlertDialog(
            onDismissRequest = { model.message = null },
            confirmButton = { TextButton(onClick = { model.message = null }) { Text("OK") } },
            text = { Text(it) },
        )
    }
}

@Composable
private fun Editor(model: VideoEditorModel, history: History<VideoEdit>, onClose: () -> Unit) {
    val edit = history.now
    val videos = rememberLauncherForActivityResult(PickMultipleVisualMedia()) { if (it.isNotEmpty()) model.addVideos(it) }
    val music = rememberLauncherForActivityResult(OpenDocument()) { if (it != null) model.setMusic(it) }
    LaunchedEffect(model.playing) {
        while (model.playing) withFrameNanos { model.followPlayer() }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.video_back, "Back", onClick = onClose)
            Row(Modifier.weight(1f)) {
                IconAction(R.drawable.video_undo, "Undo", history.canUndo, model::undo)
                IconAction(R.drawable.video_redo, "Redo", history.canRedo, model::redo)
            }
            Button(onClick = model::export, Modifier.padding(end = 8.dp)) { Text("Save copy") }
        }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                // Beside the video. Touches on the video itself stay with its captions.
                .pointerInput(model) { detectTapGestures { model.selected = null } }
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Preview(model, edit)
        }
        Row(Modifier.fillMaxWidth(), Arrangement.Center, Alignment.CenterVertically) {
            Text(clock(model.positionMs), style = MaterialTheme.typography.labelLarge)
            IconAction(
                if (model.playing) R.drawable.video_pause else R.drawable.video_play,
                if (model.playing) "Pause" else "Play",
                onClick = model::playOrPause,
            )
            Text(clock(edit.durationMs), style = MaterialTheme.typography.labelLarge)
        }
        Timeline(model, edit)
        Tools(
            model, edit,
            onAddVideo = { videos.launch(PickVisualMediaRequest(PickVisualMedia.VideoOnly)) },
            onAddMusic = { music.launch(arrayOf("audio/*", "application/ogg")) },
        )
    }
}

/** The video with the captions drawn over it by the same code that draws them into the export. */
@Composable
private fun Preview(model: VideoEditorModel, edit: VideoEdit) {
    val newest by rememberUpdatedState(edit)
    val accent = MaterialTheme.colorScheme.primary
    Box(Modifier.aspectRatio(edit.width.toFloat() / edit.height).background(Color.Black)) {
        AndroidView(
            factory = { SurfaceView(it).also(model::attach) },
            onRelease = model::detach,
            modifier = Modifier.fillMaxSize(),
        )
        model.trimFrame?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize().background(Color.Black))
        }
        Canvas(Modifier.fillMaxSize().pointerInput(model) { captionGestures(model) { newest } }) {
            val width = size.width.toInt()
            val height = size.height.toInt()
            val showing = edit.captionsAt(model.positionMs)
            drawIntoCanvas { CaptionPainter.draw(it.nativeCanvas, showing, width, height) }
            showing.firstOrNull { it.id == model.selected }?.let {
                val (halfWidth, halfHeight) = CaptionPainter.halfSize(it, width, height)
                val centre = Offset(it.x * width, it.y * height)
                rotate(it.degrees, centre) {
                    drawRect(
                        accent, centre - Offset(halfWidth, halfHeight), Size(halfWidth * 2, halfHeight * 2),
                        style = Stroke(2.dp.toPx()),
                    )
                }
            }
        }
    }
}

/** Tap a caption to select it, drag to move it, and use two fingers to resize and turn it. */
private suspend fun PointerInputScope.captionGestures(model: VideoEditorModel, edit: () -> VideoEdit) = awaitEachGesture {
    val down = awaitFirstDown()
    val touched = CaptionPainter.hit(
        edit().captionsAt(model.positionMs), down.position.x, down.position.y, size.width, size.height, 12.dp.toPx(),
    )
    down.consume()
    model.selected = touched?.id
    if (touched == null) return@awaitEachGesture
    model.pause()
    var caption: Caption = touched
    // Small movements of a tap must not move the caption.
    var travelled = Offset.Zero
    var moving = false
    do {
        val event = awaitPointerEvent()
        travelled += event.calculatePan()
        moving = moving || travelled.getDistance() > viewConfiguration.touchSlop || event.changes.count { it.pressed } > 1
        if (moving) {
            val pan = event.calculatePan()
            caption = caption.copy(
                x = caption.x + pan.x / size.width,
                y = caption.y + pan.y / size.height,
                size = caption.size * event.calculateZoom(),
                degrees = caption.degrees + event.calculateRotation(),
            )
            model.change(edit().changeCaption(touched.id) { caption }, gesture = "move ${touched.id}")
            // Reads it back within the limits, so a finger past the edge does not have to come all the way back.
            caption = edit().captions.firstOrNull { it.id == touched.id } ?: caption
        }
        event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
    model.endGesture()
}

@Composable
private fun ExportDialog(progress: Int, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
        title = { Text("Saving a copy") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth())
                Text("$progress%. Keep Darkloom open until this is done.")
            }
        },
    )
}

@Composable
private fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
internal fun IconAction(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled) { Icon(painterResource(icon), label) }
}
