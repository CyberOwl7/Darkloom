package app.darkloom.codes

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.darkloom.core.CodeContent
import app.darkloom.core.Finding
import app.darkloom.core.LinkCheck
import app.darkloom.core.Risk
import app.darkloom.design.RoundButton
import app.darkloom.design.Shade
import kotlinx.coroutines.delay

/** A button that names the code in front of the camera. Nothing opens without a tap on it. */
@Composable
fun CodeInView(model: CodeModel, onOpen: (Intent) -> Unit) {
    val code = model.inView ?: return
    LaunchedEffect(model.seenMs) {
        // A shaking hand loses the code for a moment.
        delay(2_500)
        model.lose()
    }
    // Without the check this button opens the link, so it is the only place left for a warning.
    val isSuspicious = (code.content as? CodeContent.Web)?.check?.risk == Risk.DANGER
    Row(
        Modifier.padding(horizontal = 24.dp).clip(CircleShape).background(Shade)
            .clickable(role = Role.Button) { model.choose(code)?.let { onOpen(openLink(it)) } }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(if (isSuspicious) R.drawable.codes_warning else R.drawable.codes_qr),
            if (isSuspicious) "Suspicious link" else "QR code", Modifier.size(20.dp), MaterialTheme.colorScheme.primary,
        )
        // The end of an address says whose it is, so the start is cut off.
        Text(
            code.content.title, Modifier.widthIn(max = 260.dp), Color.White, maxLines = 1,
            overflow = if (code.content is CodeContent.Web) TextOverflow.StartEllipsis else TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** What opens over the camera: a code's details, and the history if [showsHistory]. */
@Composable
fun CodeSheets(model: CodeModel, onOpen: (Intent) -> Unit, showsHistory: Boolean) {
    if (showsHistory && model.showsHistory) HistorySheet(model)
    model.open?.let { CodeSheet(it, model::close, onOpen) }
}

private val CodeContent.title get() = when (this) {
    is CodeContent.Web -> check.host.ifEmpty { "Link" }
    is CodeContent.AppLink -> if (canOpen) "Link for another app" else "Unsafe link"
    is CodeContent.Wifi -> "Wi-Fi: $name"
    is CodeContent.Phone -> number
    is CodeContent.Message -> "Message to $number"
    is CodeContent.Email -> to.ifEmpty { "Email" }
    is CodeContent.Text -> text.trim().replace('\n', ' ')
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CodeSheet(code: Code, onClose: () -> Unit, onOpen: (Intent) -> Unit) {
    val context = LocalContext.current
    val content = code.content
    val action = content.action()
    val isDangerous = (content as? CodeContent.Web)?.check?.risk == Risk.DANGER
    val open = {
        onClose()
        action?.second?.let(onOpen)
        Unit
    }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // The buttons below stay on the screen, however long the code is.
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { Details(code) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically) {
                TextButton(onClick = {
                    val password = (content as? CodeContent.Wifi)?.password
                    context.copy(password ?: (content as? CodeContent.Web)?.check?.address ?: code.text, content.isSecret)
                }) { Text(if ((content as? CodeContent.Wifi)?.password != null) "Copy password" else "Copy") }
                // The easy way out of a dangerous link is not to open it.
                if (isDangerous && action != null) TextButton(onClick = open) { Text("Open anyway") }
                if (isDangerous || action == null) {
                    Button(onClick = onClose) { Text("Close") }
                } else {
                    Button(onClick = open) { Text(action.first) }
                }
            }
        }
    }
}

@Composable
private fun Details(code: Code) {
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    when (val content = code.content) {
        is CodeContent.Web -> LinkDetails(content.check)
        is CodeContent.AppLink -> {
            Title(content.title)
            Text(content.link.take(LONGEST_SHOWN), color = grey, style = MaterialTheme.typography.bodyMedium)
            Warning(
                if (content.canOpen) {
                    Finding(Risk.CAUTION, "Another app on this phone opens “${content.scheme}” links. Darkloom cannot check what it will do.")
                } else {
                    Finding(Risk.DANGER, "“${content.scheme}” links can be misused to harm a phone, so Darkloom does not open them.")
                },
            )
        }
        is CodeContent.Wifi -> {
            Title(content.title)
            if (content.password != null) Text("Password: ${content.password}", style = MaterialTheme.typography.bodyLarge)
            if (content.security == CodeContent.Security.OPEN) {
                Warning(Finding(Risk.CAUTION, "This network has no password, so others nearby may see what you send without encryption."))
            }
            Text("Join only networks of people or places you trust.", color = grey, style = MaterialTheme.typography.bodyMedium)
        }
        is CodeContent.Message -> {
            Title(content.title)
            if (content.text.isNotEmpty()) Text(content.text.take(LONGEST_SHOWN), style = MaterialTheme.typography.bodyLarge)
            Text("Some numbers cost money. Nothing is sent until you send it.", color = grey, style = MaterialTheme.typography.bodyMedium)
        }
        is CodeContent.Phone -> {
            Title(content.title)
            Text("Some numbers cost money. Nothing is dialled until you call.", color = grey, style = MaterialTheme.typography.bodyMedium)
        }
        is CodeContent.Email -> Title(content.title)
        is CodeContent.Text -> {
            Title("Text")
            Text(content.text.take(LONGEST_SHOWN), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun LinkDetails(check: LinkCheck) {
    val address = check.address
    Title(if (address == null) "This link cannot be opened" else "This link leads to ${check.owner}")
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        if (address == null) {
            buildAnnotatedString { append(check.host) }
        } else {
            // The owner stands out, because the rest of an address can say anything.
            val start = address.indexOf("://") + 3 + check.host.length - check.owner.length
            buildAnnotatedString {
                append(address.substring(0, start))
                withStyle(SpanStyle(MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)) { append(check.owner) }
                append(address.substring(start + check.owner.length).let { if (it.length > LONGEST_SHOWN) it.take(LONGEST_SHOWN) + "…" else it })
            }
        },
        color = grey, style = MaterialTheme.typography.bodyLarge,
    )
    for (finding in check.findings.sortedByDescending { it.risk }) Warning(finding)
    if (address != null) {
        Text(
            (if (check.findings.isEmpty()) "Nothing in the address looks suspicious. " else "") +
                "Darkloom checks only the address, here on your phone. It does not know what is on the page.",
            color = grey, style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text, Modifier.semantics { heading() }, maxLines = 4, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.titleLarge,
    )
}

@Composable
private fun Warning(finding: Finding) {
    val isDanger = finding.risk == Risk.DANGER
    Row(
        Modifier.fillMaxWidth()
            .background(
                if (isDanger) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                MaterialTheme.shapes.medium,
            )
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painterResource(R.drawable.codes_warning), if (isDanger) "Danger" else "Careful", Modifier.size(20.dp),
            if (isDanger) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            finding.text, color = if (isDanger) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySheet(model: CodeModel) {
    ModalBottomSheet({ model.showsHistory = false }) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("QR codes you opened", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            TextButton(model::forgetAll) { Text("Clear all") }
        }
        Text(
            "Kept only on this phone. Wi-Fi passwords and sign-in codes are never kept.",
            Modifier.padding(horizontal = 24.dp, vertical = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        LazyColumn(Modifier.heightIn(max = 480.dp).padding(bottom = 16.dp)) {
            items(model.past, key = { it.text }) { old ->
                Row(
                    Modifier.fillMaxWidth().clickable { model.openAgain(old) }.padding(start = 24.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(Code(old.text).content.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            DateUtils.getRelativeTimeSpanString(old.timeMs).toString(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    RoundButton(R.drawable.codes_delete, "Delete") { model.forget(old) }
                }
            }
        }
    }
}

/** A code can hold thousands of letters, which would only hide the rest. */
private const val LONGEST_SHOWN = 600
