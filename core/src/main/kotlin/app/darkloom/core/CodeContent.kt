package app.darkloom.core

/** What a QR code says. Everything in it was written by a stranger, so nothing may happen without the user's tap. */
sealed interface CodeContent {
    data class Web(val check: LinkCheck) : CodeContent

    /** A link that only some other app understands. [canOpen] is false for kinds that can do harm by being opened. */
    data class AppLink(val link: String, val scheme: String, val canOpen: Boolean) : CodeContent
    data class Wifi(val name: String, val password: String?, val security: Security, val isHidden: Boolean) : CodeContent
    data class Phone(val number: String) : CodeContent
    data class Message(val number: String, val text: String) : CodeContent
    data class Email(val to: String, val link: String) : CodeContent
    data class Text(val text: String) : CodeContent

    enum class Security { OPEN, WPA2, WPA3, OTHER }

    /** Passwords and sign-in secrets, which should not be kept in a history. */
    val isSecret get() = this is Wifi || this is AppLink && scheme.startsWith("otpauth")

    companion object {
        fun of(text: String): CodeContent {
            LinkCheck.of(text)?.let { return Web(it) }
            val words = text.trim()
            val scheme = SCHEME.find(words)?.groupValues?.get(1)?.lowercase() ?: ""
            val rest = words.drop(scheme.length + 1)
            return when {
                scheme == "wifi" -> wifi(rest)
                scheme == "tel" -> number(rest)?.let(::Phone)
                scheme == "smsto" || scheme == "sms" -> number(rest.substringBefore(if (scheme == "sms") '?' else ':'))?.let {
                    Message(it, if (scheme == "smsto") rest.substringAfter(':', "") else "")
                }
                scheme == "mailto" && words.none { it.isWhitespace() } -> Email(rest.substringBefore('?'), words)
                EMAIL.matches(words) -> Email(words, "mailto:$words")
                scheme in HARMFUL -> AppLink(words, scheme, canOpen = false)
                (rest.startsWith("//") || scheme in OTHER_APPS) && words.none { it.isWhitespace() || it.isISOControl() } ->
                    AppLink(words, scheme, canOpen = true)
                else -> null
            } ?: Text(text)
        }

        /** Codes with * or # can change a phone's settings when dialled, so they stay text. */
        private fun number(written: String) = written.trim().takeIf { NUMBER.matches(it) && it.any(Char::isDigit) }

        private fun wifi(written: String): Wifi? {
            val fields = mutableMapOf<String, String>()
            val field = StringBuilder()
            var key: String? = null
            var i = 0
            while (i < written.length) {
                val char = written[i++]
                when {
                    char == '\\' && i < written.length -> field.append(written[i++])
                    char == ':' && key == null -> {
                        key = field.toString().uppercase()
                        field.clear()
                    }
                    char == ';' -> {
                        key?.let { fields.putIfAbsent(it, field.toString()) }
                        key = null
                        field.clear()
                    }
                    else -> field.append(char)
                }
            }
            key?.let { fields.putIfAbsent(it, field.toString()) }
            val name = fields["S"]?.takeIf { it.isNotEmpty() } ?: return null
            val password = fields["P"]?.takeIf { it.isNotEmpty() }
            val security = when (fields["T"]?.uppercase().orEmpty()) {
                "", "NOPASS" -> if (password == null) Security.OPEN else Security.WPA2
                "WPA", "WPA2", "WPA/WPA2" -> Security.WPA2
                "SAE", "WPA3" -> Security.WPA3
                else -> Security.OTHER
            }
            return Wifi(name, password, security, fields["H"].toBoolean())
        }

        private val SCHEME = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):""")
        private val NUMBER = Regex("""\+?[0-9 ()./-]{2,24}""")
        private val EMAIL = Regex("""[\w.+-]+@[\w-]+(\.[\w-]+)+""")
        private val HARMFUL = setOf("javascript", "vbscript", "data", "file", "content", "intent", "android-app", "blob", "view-source", "about", "chrome")
        private val OTHER_APPS = setOf("geo", "market", "bitcoin", "ethereum", "lightning", "magnet", "sip", "fido")
    }
}
