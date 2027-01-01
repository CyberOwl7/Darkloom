package app.darkloom.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.darkloom.design.PillSwitch
import app.darkloom.design.RoundButton

/** Every folder with photos or videos, and where each appears. Private ones are left out. */
@Composable
internal fun ChooseFolders(
    library: Library,
    bottom: Dp,
    onUse: (PhoneFolder, FolderUse) -> Unit,
    onMakePrivate: (PhoneFolder) -> Unit,
) {
    val settings = library.settings
    val shown = library.onPhone.filter(settings::isShown)
    val suggested = library.suggestions
    val rest = library.onPhone.filter {
        it.count > 0 && it.id !in settings.private && it.id !in library.shownFolders && it !in suggested
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom + 16.dp)) {
        item(key = "about") {
            Text(
                "Darkloom shows only the folders you choose. Of the others it knows just the name and how much is in them. " +
                    "An added folder stays out of the timeline until you choose Timeline.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        title("Shown", shown)
        items(shown, key = { it.id }) { folder ->
            Column(Modifier.animateItem().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FolderRow(folder) {
                    RoundButton(R.drawable.gallery_lock, "Make ${folder.name} private") { onMakePrivate(folder) }
                }
                PillSwitch(
                    listOf("Timeline", "Folders", "Off"), settings.useOf(folder).ordinal,
                    colour = MaterialTheme.colorScheme.surfaceContainerHigh,
                    gap = 12.dp,
                ) { onUse(folder, FolderUse.entries[it]) }
            }
        }
        for ((name, folders) in listOf("Suggestions" to suggested, "Other folders" to rest)) {
            title(name, folders)
            items(folders, key = { it.id }) { folder ->
                FolderRow(folder, Modifier.animateItem()) {
                    OutlinedButton(
                        onClick = { onUse(folder, FolderUse.FOLDERS) },
                        Modifier.semantics { contentDescription = "Add ${folder.name}" },
                    ) { Text("Add") }
                }
            }
        }
    }
}

private fun LazyListScope.title(name: String, folders: List<PhoneFolder>) {
    if (folders.isEmpty()) return
    item(key = name) {
        Text(name, Modifier.animateItem().padding(top = 28.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun FolderRow(folder: PhoneFolder, modifier: Modifier = Modifier, action: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            // Two folders can have the same name, so the path tells them apart.
            Text(
                "%,d in %s".format(folder.count, folder.path.trimEnd('/').ifEmpty { "phone storage" }),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        action()
    }
}
