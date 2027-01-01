package app.darkloom.design

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/** Asks for some words, such as a name. It closes before [onConfirm], and accepts nothing blank. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextDialog(
    title: String,
    label: String,
    start: String,
    action: String,
    singleLine: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    // Typing continues at the end of words that are already there.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(start, TextRange(start.length)))
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    // On a phone held sideways, the keyboard leaves room for only one row.
    val isShort = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 600.dp
    val confirm = {
        if (field.text.isNotBlank()) {
            onDismiss()
            onConfirm(field.text.trim())
        }
    }
    val input = @Composable { modifier: Modifier ->
        OutlinedTextField(
            field, { field = it }, modifier.focusRequester(focus),
            label = { Text(if (isShort) title else label) },
            keyboardOptions = KeyboardOptions(imeAction = if (singleLine) ImeAction.Done else ImeAction.Default),
            keyboardActions = KeyboardActions(onDone = { confirm() }),
            singleLine = singleLine,
            maxLines = if (singleLine || isShort) 1 else Int.MAX_VALUE,
        )
    }
    val cancelButton = @Composable { TextButton(onDismiss) { Text("Cancel") } }
    val confirmButton = @Composable { TextButton(confirm, enabled = field.text.isNotBlank()) { Text(action) } }
    if (isShort) {
        BasicAlertDialog(onDismiss) {
            Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    input(Modifier.weight(1f))
                    cancelButton()
                    confirmButton()
                }
            }
        }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { input(Modifier) },
            confirmButton = confirmButton,
            dismissButton = cancelButton,
        )
    }
}
