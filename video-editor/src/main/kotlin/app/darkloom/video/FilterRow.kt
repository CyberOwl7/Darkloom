package app.darkloom.video

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.darkloom.core.Filters
import app.darkloom.core.Look
import app.darkloom.core.NamedLook
import app.darkloom.engine.LookStore
import app.darkloom.engine.PhotoRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app's filters, which sit under the clip's own settings, and the looks the user saved in the
 * photo editor, which replace them. [frameOf] reads a small picture of the clip to show them on.
 */
@Composable
internal fun FilterRow(clip: Clip, frameOf: (Clip) -> Bitmap?, onPick: (Look) -> Unit) {
    val context = LocalContext.current
    val saved by produceState(emptyList<NamedLook>()) {
        // A damaged file must not stop the editor. The photo editor is where saved looks are managed.
        value = inBackground { LookStore(context).load() } ?: emptyList()
    }
    val samples = remember(clip.uri, clip.startMs) { mutableStateMapOf<Look, ImageBitmap>() }
    LaunchedEffect(samples, saved) {
        val frame = inBackground { frameOf(clip) } ?: return@LaunchedEffect
        samples[Look.NEUTRAL] = frame.asImageBitmap()
        for (look in (Filters.all + saved).map { it.look }) {
            if (look !in samples) inBackground { PhotoRenderer().render(frame, look) }?.let { samples[look] = it.asImageBitmap() }
        }
    }

    val look = clip.look
    val filter = look.filter
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Sample("None", samples[Look.NEUTRAL], filter == null) { onPick(look.copy(filter = null)) } }
        items(Filters.all, key = { "filter ${it.name}" }) { named ->
            Sample(named.name, samples[named.look], filter?.copy(strength = 1f) == named.look) {
                onPick(look.copy(filter = named.look))
            }
        }
        items(saved, key = { "saved ${it.name}" }) { named ->
            Sample(named.name, samples[named.look], look == named.look) { onPick(named.look) }
        }
    }
}

/** Null if it fails, because a missing sample should not get in the user's way. */
private suspend fun <T> inBackground(block: () -> T): T? = try {
    withContext(Dispatchers.IO) { block() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

@Composable
private fun Sample(name: String, picture: ImageBitmap?, selected: Boolean, onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    Column(
        Modifier.width(72.dp).selectable(selected, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val outline = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
        Box(Modifier.size(72.dp).border(3.dp, outline, shape).padding(3.dp).clip(shape).background(Color.DarkGray)) {
            if (picture != null) Image(picture, null, Modifier.size(72.dp), contentScale = ContentScale.Crop)
        }
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
    }
}
