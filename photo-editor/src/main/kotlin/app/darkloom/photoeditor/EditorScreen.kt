package app.darkloom.photoeditor

import android.content.pm.ActivityInfo
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import app.darkloom.design.RoundButton
import app.darkloom.design.TextDialog
import app.darkloom.design.ToolButton
import app.darkloom.design.scrollSideways
import kotlinx.coroutines.launch

private enum class Tool(val title: String, val icon: Int) {
    RAW("RAW", R.drawable.photo_raw), FILTERS("Filters", R.drawable.photo_filters), LIGHT("Light", R.drawable.photo_light),
    COLOUR("Colour", R.drawable.photo_colour), CURVES("Curves", R.drawable.photo_curves), CROP("Crop", R.drawable.photo_crop),
    REMOVE("Remove", R.drawable.photo_remove), MARKUP("Markup", R.drawable.photo_markup),
}

/** Edits one photo. The original is never changed: saving makes a copy, which can be opened and adjusted again. */
@Composable
fun PhotoEditorScreen(photo: Uri, eraser: Eraser?, onClose: () -> Unit, onSaved: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = remember(photo) { EditorModel(context.applicationContext, photo, eraser) }
    // Still set after Android closed the app in the background, when the unsaved work is in a draft.
    var wasOpen by rememberSaveable(photo.toString()) { mutableStateOf(false) }
    LaunchedEffect(model) {
        val continueDraft = wasOpen
        wasOpen = true
        model.run(continueDraft)
    }
    LifecycleStartEffect(model) { onStopOrDispose { model.keepDraft() } }
    ShowHdr()

    var leaving by remember { mutableStateOf(false) }
    val leave = { if (model.hasChanges) leaving = true else onClose() }
    BackHandler { if (!model.isSaving) leave() }
    val save = { updateCopy: Boolean ->
        scope.launch {
            model.save(updateCopy)?.let {
                val news = if (updateCopy) "Copy updated" else "Saved as a copy. The original is unchanged."
                Toast.makeText(context, news, Toast.LENGTH_SHORT).show()
                onSaved(it)
            }
        }
        Unit
    }

    var tool by rememberSaveable { mutableStateOf(Tool.FILTERS) }
    var aspect by remember(model) { mutableStateOf<Float?>(null) }
    val markup = remember(model) { MarkupState(model) }
    val removing = remember(model) { RemoveState(model) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TopBar(model, leave, save)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val wide = maxWidth > maxHeight
                val picture = @Composable { modifier: Modifier ->
                    Box(modifier.padding(8.dp), contentAlignment = Alignment.Center) {
                        when {
                            model.original == null -> if (model.message == null) CircularProgressIndicator()
                            tool == Tool.CROP -> CropView(model, aspect, Modifier.fillMaxSize())
                            tool == Tool.REMOVE -> removing.View(Modifier.fillMaxSize())
                            tool == Tool.MARKUP -> markup.View(Modifier.fillMaxSize())
                            else -> PictureView(model, Modifier.fillMaxSize())
                        }
                    }
                }
                val controls = @Composable { modifier: Modifier ->
                    val tools = Tool.entries.filter {
                        (it != Tool.RAW || model.raw != null) && (it != Tool.REMOVE || model.canRemove)
                    }
                    Column(modifier) {
                        if (model.original != null) {
                            Box(
                                // Tools share one height, so that the photo stays still when the tool changes.
                                Modifier.weight(1f, fill = wide).heightIn(min = if (model.raw == null) PANEL else RAW_PANEL).fillMaxWidth()
                                    .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                when (tool) {
                                    Tool.RAW -> model.raw?.let { RawPanel(model, it) }
                                    Tool.FILTERS -> FilterPanel(model)
                                    Tool.LIGHT -> LightPanel(model)
                                    Tool.COLOUR -> ColourPanel(model)
                                    Tool.CURVES -> CurvePanel(model)
                                    Tool.CROP -> CropPanel(model, aspect) { aspect = it }
                                    Tool.REMOVE -> removing.Panel()
                                    Tool.MARKUP -> markup.Panel()
                                }
                            }
                        }
                        // Seven fit side by side on most phones. An eighth would squeeze their names.
                        val fits = tools.size <= 7
                        Row((if (fits) Modifier.fillMaxWidth() else Modifier.scrollSideways()).padding(horizontal = 8.dp).selectableGroup()) {
                            for (t in tools) {
                                val place = remember { BringIntoViewRequester() }
                                // With some room beside it, because the row fades out where it goes on.
                                val whole = with(LocalDensity.current) { Rect(-32.dp.toPx(), 0f, 92.dp.toPx(), 1f) }
                                if (!fits && tool == t) LaunchedEffect(whole) { place.bringIntoView(whole) }
                                ToolButton(
                                    t.icon, t.title, if (fits) Modifier.weight(1f) else Modifier.bringIntoViewRequester(place).width(60.dp),
                                    isOn = tool == t,
                                ) { tool = t }
                            }
                        }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        picture(Modifier.weight(1f).fillMaxHeight())
                        controls(Modifier.width(360.dp).fillMaxHeight())
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        picture(Modifier.weight(1f).fillMaxWidth())
                        controls(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }

    if (leaving) {
        ConfirmDialog("Discard your changes?", "They have not been saved.", "Discard", { leaving = false }, onClose)
    }
    model.message?.let { text ->
        AlertDialog(
            onDismissRequest = model::messageSeen,
            confirmButton = { TextButton(model::messageSeen) { Text("OK") } },
            text = { Text(text) },
        )
    }
    if (model.isSaving) {
        Dialog({}, DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
            CircularProgressIndicator()
        }
    }
}

/** Enough for four sliders. */
private val PANEL = 208.dp

/** Enough for the five of a RAW photo. */
private val RAW_PANEL = 256.dp

@Composable
private fun TopBar(model: EditorModel, onClose: () -> Unit, onSave: (updateCopy: Boolean) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(R.drawable.photo_close, "Close", onClick = onClose)
        Spacer(Modifier.weight(1f))
        RoundButton(R.drawable.photo_undo, "Undo", enabled = model.history.canUndo, onClick = model.history::undo)
        RoundButton(R.drawable.photo_redo, "Redo", enabled = model.history.canRedo, onClick = model.history::redo)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.padding(end = 8.dp)) {
            Button(
                onClick = { if (model.canUpdateCopy) choosing = true else onSave(false) },
                enabled = model.hasChanges && !model.isSaving,
            ) { Text("Save") }
            DropdownMenu(choosing, { choosing = false }) {
                for ((title, updateCopy) in listOf("Update this copy" to true, "Save as a new copy" to false)) {
                    DropdownMenuItem(
                        text = { Text(title) },
                        onClick = {
                            choosing = false
                            onSave(updateCopy)
                        },
                    )
                }
            }
        }
    }
}

/** The markup tool's choices, shared by the photo and the panel under it. */
private class MarkupState(private val model: EditorModel) {
    private var tool by mutableStateOf(MarkTool.PEN)
    private var colour by mutableIntStateOf(MARK_COLOURS[2].second)
    private var slider by mutableFloatStateOf(0.35f)
    private var selected by mutableStateOf<Int?>(null)
    /** Where new words go, while the user types them. */
    private var adding by mutableStateOf<Pair<Float, Float>?>(null)
    private var rewording by mutableStateOf(false)

    // Undo can remove the selected words or put a line in their place.
    private val label get() = selected?.let(model.edit.marks::getOrNull) as? Label

    /** The slider's position as a part of the visible photo's longer side. Words are far larger than lines. */
    private fun markSize() = when (tool) {
        MarkTool.TEXT -> 0.02f + 0.13f * slider * slider
        MarkTool.HIGHLIGHTER -> 0.01f + 0.07f * slider
        else -> 0.002f + 0.03f * slider * slider
    }

    private fun visiblePart(): Float {
        val photo = model.original ?: return 1f
        val (w, h) = model.edit.framing.outputSize(photo.width, photo.height)
        return maxOf(w, h).toFloat() / maxOf(photo.width, photo.height)
    }

    private fun Edit.withLabel(change: Label.() -> Label): Edit {
        val at = selected ?: return this
        val label = label ?: return this
        return copy(marks = marks.toMutableList().apply { set(at, label.change()) })
    }

    @Composable
    fun View(modifier: Modifier) {
        MarkupView(
            model, tool, colour, markSize(), selected,
            onSelect = { selected = it },
            onAddText = { x, y -> adding = x to y },
            modifier,
        )
        adding?.let { (x, y) ->
            TextDialog("Add words", "Words", "", "Add", singleLine = false, { adding = null }) { text ->
                val photo = model.original ?: return@TextDialog
                val framing = model.edit.framing
                val placement = Placement(framing.placement(photo.width, photo.height), photo.width, photo.height)
                val new = Label(colour, markSize() * visiblePart(), text, x, y, placement.uprightAngle())
                model.change { copy(marks = marks + new) }
                selected = model.edit.marks.lastIndex
            }
        }
        val current = label
        if (rewording && current != null) {
            TextDialog("Change words", "Words", current.text, "Change", singleLine = false, { rewording = false }) { text ->
                model.change { withLabel { copy(text = text) } }
            }
        }
    }

    @Composable
    fun Panel() = MarkupPanel(
        tool = tool,
        onTool = {
            tool = it
            selected = null
        },
        colour = colour,
        onColour = {
            colour = it
            if (tool == MarkTool.TEXT) model.change { withLabel { copy(colour = it) } }
        },
        size = slider,
        onSize = {
            slider = it
            if (tool == MarkTool.TEXT) model.drag { withLabel { copy(size = markSize() * visiblePart()) } }
        },
        onSizeDone = model::settle,
        hasSelection = label != null,
        onEditText = { rewording = true },
        onDeleteText = {
            val at = selected
            selected = null
            model.change { copy(marks = marks.filterIndexed { i, _ -> i != at }) }
        },
    )
}

@Composable
internal fun ConfirmDialog(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton({
                onDismiss()
                onConfirm()
            }) { Text(action) }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

/** Lets an Ultra HDR photo use the screen's extra brightness, as it will after saving. */
@Composable
private fun ShowHdr() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.colorMode = ActivityInfo.COLOR_MODE_HDR
        onDispose { window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT }
    }
}
