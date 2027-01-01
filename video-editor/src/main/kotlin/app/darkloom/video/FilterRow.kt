package app.darkloom.video

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.darkloom.core.Filters
import app.darkloom.core.Look
import app.darkloom.core.NamedLook
import app.darkloom.design.LookSample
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
    // A saved look may hold a filter too, but only the saved look is then marked. "None" takes all of it away.
    val current = saved.find { it.look == look }
    LazyRow(contentPadding = PaddingValues(horizontal = SIDE), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            LookSample("None", samples[Look.NEUTRAL], current == null && filter == null) {
                onPick(if (current != null) Look.NEUTRAL else look.copy(filter = null))
            }
        }
        items(Filters.all, key = { "filter ${it.name}" }) { named ->
            LookSample(named.name, samples[named.look], current == null && filter?.copy(strength = 1f) == named.look) {
                onPick(look.copy(filter = named.look))
            }
        }
        items(saved, key = { "saved ${it.name}" }) { named ->
            LookSample(named.name, samples[named.look], named == current) { onPick(named.look) }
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
