package app.darkloom.codes

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.PersistableBundle
import android.provider.Settings
import androidx.core.net.toUri
import app.darkloom.core.CodeContent
import app.darkloom.core.CodeContent.Security

internal fun openLink(address: String): Intent =
    // Browsable limits it to what other apps offer to open from a web page.
    Intent(Intent.ACTION_VIEW, address.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)

/** What the code is for, with the button's name. Each only opens another app, where the user decides again. */
internal fun CodeContent.action(): Pair<String, Intent>? = when (this) {
    is CodeContent.Web -> check.address?.let { "Open" to openLink(it) }
    is CodeContent.AppLink -> if (canOpen) "Open the app" to openLink(link) else null
    is CodeContent.Phone -> "Call" to Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
    is CodeContent.Message -> "Write" to Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).putExtra("sms_body", text)
    is CodeContent.Email -> "Write" to Intent(Intent.ACTION_SENDTO, link.toUri())
    is CodeContent.Wifi -> joinWifi()?.let { "Join" to it }
    is CodeContent.Text -> null
}

/** Android shows the network and asks before it joins. */
private fun CodeContent.Wifi.joinWifi(): Intent? = try {
    val network = WifiNetworkSuggestion.Builder().setSsid(name).setIsHiddenSsid(isHidden)
    when (security) {
        Security.OPEN -> Unit
        Security.WPA2 -> network.setWpa2Passphrase(password.orEmpty())
        Security.WPA3 -> network.setWpa3Passphrase(password.orEmpty())
        Security.OTHER -> throw IllegalArgumentException("Android does not add these")
    }
    Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
        .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(network.build()))
} catch (_: IllegalArgumentException) {
    null
}

/** Android shows that it was copied, but hides a secret there. */
internal fun Context.copy(text: String, isSecret: Boolean) {
    val clip = ClipData.newPlainText("QR code", text)
    if (isSecret) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
