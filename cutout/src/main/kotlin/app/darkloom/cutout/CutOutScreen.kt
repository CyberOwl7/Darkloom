package app.darkloom.cutout

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.darkloom.design.EmptyState
import app.darkloom.design.RoundButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface Result {
    data object Working : Result
    data class Done(val picture: Bitmap) : Result
    data class Failed(val why: String) : Result
}

/** Shows the subject of [photo] without its background, to save as a new picture or share. */
@Composable
fun CutOutScreen(photo: Uri, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember(photo) { mutableStateOf<Uri?>(null) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val result by produceState<Result>(Result.Working, photo) {
        value = withContext(Dispatchers.Default) {
            try {
                CutOut.make(context, photo)?.let { Result.Done(it) }
                    ?: Result.Failed("No clear subject was found in this photo.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Result.Failed("This photo could not be opened.")
            }
        }
    }

    /** Saves once, then shares or shows that same file. */
    fun save(picture: Bitmap, then: (Uri) -> Unit) {
        if (saving) return
        saving = true
        problem = null
        scope.launch {
            try {
                val uri = saved ?: withContext(Dispatchers.IO) { CutOut.save(context.contentResolver, picture) }
                saved = uri
                then(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                problem = "The picture was not saved"
            } finally {
                saving = false
            }
        }
    }

    BackHandler(onBack = onClose)
    val picture = (result as? Result.Done)?.picture
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(R.drawable.cutout_close, "Close", onClick = onClose)
            Spacer(Modifier.weight(1f))
            RoundButton(R.drawable.cutout_share, "Share", enabled = picture != null && !saving) {
                picture?.let { save(it) { uri -> share(context, uri) } }
            }
            Button(
                onClick = { picture?.let { save(it) {} } },
                Modifier.padding(horizontal = 8.dp),
                enabled = picture != null && !saving && saved == null,
            ) { Text("Save") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
            when (val now = result) {
                Result.Working -> CircularProgressIndicator()
                is Result.Failed -> EmptyState(R.drawable.cutout_subject, now.why)
                is Result.Done -> Image(
                    remember(now.picture) { now.picture.asImageBitmap() },
                    "The subject without its background",
                    Modifier.fillMaxSize().checkerboard(),
                    contentScale = ContentScale.Fit,
                )
            }
        }
        val news = when {
            problem != null -> problem
            saved != null -> "Saved to Pictures/Darkloom"
            picture != null -> "Saving makes a new picture. The photo stays as it is."
            else -> null
        }
        Text(
            news.orEmpty(), Modifier.fillMaxWidth().padding(16.dp), MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** The usual sign for see-through. */
private fun Modifier.checkerboard() = drawBehind {
    val side = 12.dp.toPx()
    drawRect(Color(0xFF3A3A3A))
    var y = 0
    while (y * side < size.height) {
        var x = y % 2
        while (x * side < size.width) {
            val corner = Offset(x * side, y * side)
            drawRect(
                Color(0xFF4A4A4A), corner,
                Size(minOf(side, size.width - corner.x), minOf(side, size.height - corner.y)),
            )
            x += 2
        }
        y++
    }
}

private fun share(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, null, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null))
}
