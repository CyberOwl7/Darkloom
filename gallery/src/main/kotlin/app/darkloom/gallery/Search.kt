package app.darkloom.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.darkloom.design.EmptyState
import app.darkloom.design.RoundButton
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.flow.Flow

/** Finds photos by what is in them. The app supplies it, so the gallery does not know how it works. */
interface PhotoSearch {
    /** [read] of [total] photos can be found by what is in them. */
    data class State(val isOn: Boolean, val read: Int, val total: Int)

    val state: Flow<State>
    fun turnOn()
    suspend fun turnOff()
    /** Leaves out photos outside these folders, and forgets what it knows about them. */
    suspend fun limitTo(folders: Set<Long>)
    /** Looks at photos it has not seen yet. Runs until it is done or cancelled. */
    suspend fun update()
    suspend fun find(word: String): Set<Long>
}

private val MARKS = Regex("\\p{Mn}+")
private val GAPS = Regex("[^\\p{L}\\p{N}]+")

/** Lower case words without accents. */
internal fun searchWords(text: String): List<String> =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase().split(GAPS).filter { it.isNotEmpty() }

/** Whether a word names the photo's date, folder or kind, which needs no look inside the photo. */
internal class DetailMatcher(private val zone: ZoneId, private val locale: Locale) {
    private val months = (1..12).associateWith {
        searchWords(java.time.Month.of(it).getDisplayName(TextStyle.FULL_STANDALONE, locale))
    }
    private val folders = HashMap<String, List<String>>()

    fun matches(item: MediaItem, word: String): Boolean {
        val date = Instant.ofEpochMilli(item.takenMs).atZone(zone)
        return word == "${date.year}" ||
            word.length >= 3 && months.getValue(date.monthValue).any { it.startsWith(word) } ||
            folders.getOrPut(item.folderName) { searchWords(item.folderName) }.any { it.startsWith(word) } ||
            word in (if (item.isVideo) VIDEO else PHOTO) ||
            item.isFavourite && word in FAVOURITE ||
            item.isRaw && word == "raw"
    }

    private companion object {
        val VIDEO = setOf("video", "videos")
        val PHOTO = setOf("photo", "photos")
        val FAVOURITE = setOf("favourite", "favourites", "favorite", "favorites")
    }
}

/** Photos that match every word of [query], in the order of [items]. */
internal suspend fun findItems(
    items: List<MediaItem>,
    query: String,
    details: DetailMatcher,
    find: suspend (String) -> Set<Long>,
): List<MediaItem> {
    val words = searchWords(query)
    if (words.isEmpty()) return emptyList()
    return words.fold(items) { left, word ->
        val inside = find(word)
        left.filter { it.id in inside || details.matches(it, word) }
    }
}

@Composable
internal fun SearchBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    // Coming back from a photo keeps the results in view instead of opening the keyboard over them.
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(R.drawable.gallery_back, "Close search", onClick = onClose)
        BasicTextField(
            query, onQuery,
            Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "Search" },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            decorationBox = { field ->
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text("Beach, receipt, May 2026", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    field()
                }
            },
        )
        if (query.isNotEmpty()) RoundButton(R.drawable.gallery_close, "Clear") { onQuery("") }
    }
}

/** Offers to look inside photos, or says how far that has come. */
@Composable
internal fun SearchStatus(state: PhotoSearch.State, explain: Boolean, onTurnOn: () -> Unit, onTurnOff: () -> Unit) {
    if (!state.isOn && !explain) {
        // The results need the room.
        TextButton(onTurnOn, Modifier.padding(horizontal = 12.dp)) { Text("Look inside my photos too") }
        return
    }
    if (!state.isOn) {
        Column(
            Modifier.padding(12.dp).fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.large).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Dates, folders, \"video\" and \"favourite\" work now. To also find things and writing inside " +
                    "photos, Darkloom has to look at each one. It does this on your phone and sends nothing anywhere.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = onTurnOn) { Text("Look inside my photos") }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                state.total == 0 -> "Getting ready"
                state.read < state.total ->
                    "%,d of %,d can be searched. The rest follow while this is open or the phone is charging."
                        .format(state.read, state.total)
                else -> "All photos and videos can be searched"
            },
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(onClick = onTurnOff) { Text("Turn off") }
    }
}

@Composable
internal fun NothingFound(query: String, modifier: Modifier) {
    EmptyState(
        R.drawable.gallery_search,
        if (searchWords(query).isEmpty()) "Type what you are looking for" else "Nothing found for \"${query.trim()}\"",
        modifier,
    )
}
