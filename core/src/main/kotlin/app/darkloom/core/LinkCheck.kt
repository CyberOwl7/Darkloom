package app.darkloom.core

import java.io.ByteArrayOutputStream
import java.net.IDN

/** How much to warn about something in a link. */
enum class Risk { NONE, CAUTION, DANGER }

data class Finding(val risk: Risk, val text: String)

/**
 * Where a web link really leads, worked out from the link alone: nothing is sent anywhere, so a page that is
 * bad behind an ordinary address goes unnoticed. Read a link as browsers do, tricks included, and open only
 * [address], which is written so plainly that every app reads it alike.
 */
data class LinkCheck(
    /** Null if the link should not be opened at all. */
    val address: String?,
    /** In the letters that computers use, where look-alikes cannot hide. */
    val host: String,
    /** The end of [host] that says whose site it is. Everything before it can be made up freely. */
    val owner: String,
    val findings: List<Finding>,
) {
    val risk get() = findings.maxOfOrNull { it.risk } ?: Risk.NONE

    companion object {
        /** Null if [text] is not a web link. */
        fun of(text: String): LinkCheck? {
            // Browsers drop these wherever they are.
            val link = text.trim { it <= ' ' }.filter { it !in "\t\r\n" }
            val start = WEB.find(link)
            return when {
                start != null -> check(start.groupValues[1].lowercase(), link.substring(start.range.last + 1))
                isBare(link) -> check("https", link)
                else -> null
            }
        }

        /** An address without "https://" in front. Other words with a dot in them must not become links. */
        private fun isBare(link: String): Boolean {
            val host = BARE.matchEntire(link)?.groupValues?.get(1) ?: return false
            return host.startsWith("www.", ignoreCase = true) || host.substringAfterLast('.').lowercase() in COMMON_ENDINGS
        }

        private fun check(scheme: String, afterScheme: String): LinkCheck {
            val end = afterScheme.indexOfAny(charArrayOf('/', '\\', '?', '#')).let { if (it < 0) afterScheme.length else it }
            val authority = afterScheme.substring(0, end)
            val written = authority.substringAfterLast('@')
            val port = PORT.find(written)
            val name = if (port == null) written else written.substring(0, port.range.first)
            val number = port?.groupValues?.get(1).orEmpty()
            val host = plainHost(name) ?: return refuse(name, "This address cannot be read safely, so Darkloom does not open it.")
            if (number.isNotEmpty() && (number.toIntOrNull() ?: -1) !in 1..65_535) {
                return refuse(host, "This address is not valid, so Darkloom does not open it.")
            }
            val isNumber = IPV4.matches(host) || host.startsWith("[")
            val owner = if (isNumber) host else ownerOf(host)
            val ownPort = number.trimStart('0').takeIf { it.isNotEmpty() && it != if (scheme == "https") "443" else "80" }
            val rest = plainRest(afterScheme.substring(end))
            val findings = buildList {
                fun danger(text: String) = add(Finding(Risk.DANGER, text))
                fun caution(text: String) = add(Finding(Risk.CAUTION, text))
                if ('@' in authority) {
                    danger("The link starts with “${shorten(authority.substringBeforeLast('@'))}” to look familiar, but it leads to $owner.")
                }
                if (isNumber) {
                    caution(
                        if (isPrivate(host)) "This is a device on your own network, such as a router."
                        else "The address is a number instead of a name. Honest sites rarely do this.",
                    )
                } else {
                    if ('.' !in host || host.endsWith(".local")) caution("This is a device on your own network, such as a router.")
                    checkNames(host, owner)
                    if (owner in SHORTENERS) {
                        caution("This is a short link. It hides where it ends, and Darkloom cannot tell without visiting it.")
                    }
                    SHARED.find { host.endsWith(".$it") }?.let {
                        caution("Anyone can put a page on $it, so the name says little about who made this one.")
                    }
                }
                if (scheme == "http") caution("The connection is not encrypted. Do not type passwords or card numbers there.")
                if (ownPort != null) caution("It uses an unusual port, $ownPort.")
                val path = rest.substringBefore('?').substringBefore('#')
                if (decode(path).substringAfterLast('.').lowercase() in PROGRAMS) caution("It downloads a program or app.")
                passedOnTo(rest, owner)?.let { caution("It may pass you on to $it.") }
            }
            return LinkCheck("$scheme://$host${ownPort?.let { ":$it" }.orEmpty()}$rest", host, owner, findings)
        }

        private fun refuse(host: String, why: String) = LinkCheck(null, shorten(host), "", listOf(Finding(Risk.DANGER, why)))

        private fun shorten(text: String) = decode(text).filterNot { it.isISOControl() || Character.getType(it) == FORMAT }
            .let { if (it.length > 40) it.take(40) + "…" else it }

        /** Names that are made to be mistaken for others. */
        private fun MutableList<Finding>.checkNames(host: String, owner: String) {
            fun danger(text: String) = add(Finding(Risk.DANGER, text))
            val shown = readable(host)
            val isForeign = shown != host || host.split('.').any { it.startsWith("xn--") }
            val label = readable(owner).substringBefore('.')
            val before = host.removeSuffix(owner).trim('.').split('.').filter { it.isNotEmpty() }

            val plain = lookAlike(label)
            val copied = BRANDS.keys.find { brand ->
                label != brand && (plain == lookAlike(brand) || brand.length >= 6 && isOneSlipAway(plain, brand))
            }
            val named = BRANDS.keys.find { brand ->
                label != brand && (before + label.split('-')).any { lookAlike(readable(it)) == lookAlike(brand) }
            }
            when {
                copied != null -> danger("The name looks almost like ${BRANDS[copied]}, but it is not.")
                named != null -> danger("It mentions ${BRANDS[named]}, but the site belongs to $owner.")
                before.any { it in listOf("com", "net", "org") } ->
                    danger("The address is built to look like another one. The site belongs to $owner.")
            }
            if (isForeign) {
                val isMixed = shown.split('.').any { part -> part.any { it in 'a'..'z' } && part.any { it in LOOK_ALIKES } }
                add(
                    Finding(
                        if (isMixed) Risk.DANGER else Risk.CAUTION,
                        if (shown == host) "The name has letters that Darkloom cannot show."
                        else "It is shown as “$shown”, with letters that can pass for others. Compare it closely.",
                    ),
                )
            }
        }

        /** A name as people read it. Java knows only old letters unless told to allow others. */
        private fun readable(name: String) = IDN.toUnicode(name, IDN.ALLOW_UNASSIGNED)

        /** Another site's address inside this one, as links that redirect have. */
        private fun passedOnTo(rest: String, owner: String): String? {
            var words = rest
            repeat(3) {
                for (inner in INNER.findAll(words)) {
                    val host = plainHost(inner.groupValues[1].substringAfterLast('@').substringBefore(':')) ?: continue
                    if ('.' in host && ownerOf(host) != owner) return host
                }
                words = decode(words)
            }
            return null
        }

        /** The host as browsers understand it, or null if that is not certain. */
        private fun plainHost(written: String): String? {
            if (written.startsWith("[")) return written.lowercase().takeIf { IPV6.matches(it) }
            val name = decode(written)
            // Java would turn these into other letters than browsers do, and so lead somewhere else.
            if (name.any { it in "ßẞς\u200C\u200D" }) return null
            val host = try {
                IDN.toASCII(name, IDN.ALLOW_UNASSIGNED).lowercase().removeSuffix(".")
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (host.length > 253 || !HOST.matches(host)) return null
            val last = host.substringAfterLast('.')
            return if (last.all { it.isDigit() } || HEX.matches(last)) numberHost(host) else host
        }

        /** Browsers also take addresses such as 3232235777 and 0xC0.0xA8.1.1 for numbers. */
        private fun numberHost(host: String): String? {
            val parts = host.split('.').map {
                when {
                    HEX.matches(it) -> if (it.length == 2) 0L else it.drop(2).toLongOrNull(16)
                    it.length > 1 && it.startsWith('0') -> it.toLongOrNull(8)
                    else -> it.toLongOrNull()
                } ?: return null
            }
            if (parts.size > 4 || parts.dropLast(1).any { it > 255 } || parts.last() >= 1L shl 8 * (5 - parts.size)) return null
            var value = parts.last()
            parts.dropLast(1).forEachIndexed { i, part -> value += part shl 8 * (3 - i) }
            return (3 downTo 0).joinToString(".") { "${value shr 8 * it and 255}" }
        }

        private fun isPrivate(host: String): Boolean {
            if (host.startsWith("[")) return host == "[::1]" || LOCAL_IPV6.containsMatchIn(host)
            val (a, b) = host.split('.').map { it.toInt() }
            return a == 10 || a == 127 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254
        }

        /** Close enough without the long public list of endings. At worst it names too much or too little of a rare one. */
        private fun ownerOf(host: String): String {
            SHARED.find { host.endsWith(".$it") }?.let { return host.removeSuffix(".$it").substringAfterLast('.') + ".$it" }
            val labels = host.split('.')
            val isCountry = labels.last().length == 2 && labels.size > 2 && labels[labels.size - 2] in SECOND_ENDINGS
            return labels.takeLast(if (isCountry) 3 else 2).joinToString(".")
        }

        /** The path and everything after it, with only characters that no app can misread. */
        private fun plainRest(rest: String): String {
            val path = rest.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) rest.length else it }
            val slashed = rest.substring(0, path).replace('\\', '/') + rest.substring(path)
            return buildString {
                for (byte in slashed.toByteArray()) {
                    val char = (byte.toInt() and 0xFF).toChar()
                    if (char in '!'..'~' && char !in "\"<>\\^`{|}") append(char) else append("%%%02X".format(char.code))
                }
            }.let { if (it.startsWith("/")) it else "/$it" }
        }

        private fun decode(text: String): String {
            if ('%' !in text) return text
            val bytes = ByteArrayOutputStream()
            var i = 0
            while (i < text.length) {
                val code = if (text[i] == '%' && i + 2 < text.length) text.substring(i + 1, i + 3).takeIf(CODE::matches) else null
                if (code != null) {
                    bytes.write(code.toInt(16))
                    i += 3
                } else {
                    // Whole characters, because some are made of two halves.
                    val size = Character.charCount(text.codePointAt(i))
                    bytes.write(text.substring(i, i + size).toByteArray())
                    i += size
                }
            }
            return bytes.toByteArray().decodeToString()
        }

        /** The same for all names that look the same at a glance. */
        private fun lookAlike(name: String) = name.lowercase()
            .map { LOOK_ALIKES[it] ?: DIGITS[it] ?: it }.joinToString("")
            .replace("rn", "m").replace("vv", "w").replace('i', 'l')

        /** Whether one letter was added, left out, changed or swapped with its neighbour. */
        private fun isOneSlipAway(a: String, b: String): Boolean {
            if (a == b) return false
            val same = a.commonPrefixWith(b).length
            val restA = a.drop(same)
            val restB = b.drop(same)
            return restA.drop(1) == restB.drop(1) || restA.drop(1) == restB || restA == restB.drop(1) ||
                restA.length > 1 && restB.length > 1 && restA[0] == restB[1] && restA[1] == restB[0] && restA.drop(2) == restB.drop(2)
        }

        private val FORMAT = Character.FORMAT.toInt()
        private val WEB = Regex("^(https?):[/\\\\]*", RegexOption.IGNORE_CASE)
        private val BARE = Regex("""([\p{L}\p{N}-]+(?:\.[\p{L}\p{N}-]+)+)(?::\d+)?(?:[/?#]\S*)?""")
        private val PORT = Regex(""":(\d*)$""")
        private val HOST = Regex("""[a-z0-9_-]+(\.[a-z0-9_-]+)*""")
        private val HEX = Regex("0x[0-9a-f]*")
        private val CODE = Regex("[0-9a-fA-F]{2}")
        private val IPV4 = Regex("""\d+\.\d+\.\d+\.\d+""")
        private val IPV6 = Regex("""\[[0-9a-f:]*:[0-9a-f:.]*]""")
        private val LOCAL_IPV6 = Regex("""^\[(f[cd]|fe[89ab])""")
        private val INNER = Regex("""https?:[/\\]+([^/\\?#&\s]+)""", RegexOption.IGNORE_CASE)

        private val COMMON_ENDINGS = setOf(
            "com", "net", "org", "info", "biz", "io", "app", "dev", "me", "co", "eu", "ly", "gl", "gg", "tv", "shop", "site", "online",
            "de", "uk", "fr", "nl", "be", "it", "es", "pt", "pl", "ch", "at", "se", "no", "dk", "fi", "ie", "cz", "ru", "us", "ca",
            "au", "nz", "jp", "kr", "cn", "in", "br", "mx", "za",
        )
        private val SECOND_ENDINGS = setOf("co", "com", "org", "net", "gov", "edu", "ac", "or", "ne", "go", "gob", "gouv", "gv", "nhs", "ltd", "plc")
        private val PROGRAMS = setOf("apk", "apks", "apkm", "xapk", "exe", "msi", "bat", "scr", "jar", "dmg", "pkg", "ipa")

        private val SHORTENERS = setOf(
            "bit.ly", "bitly.com", "tinyurl.com", "t.co", "goo.gl", "ow.ly", "is.gd", "v.gd", "buff.ly", "rebrand.ly", "cutt.ly", "shorturl.at",
            "rb.gy", "t.ly", "tiny.cc", "bl.ink", "lnkd.in", "s.id", "shorte.st", "adf.ly", "qrco.de", "qr.io", "qr.link", "me-qr.com",
            "q-r.to", "l.ead.me", "ead.me", "linktr.ee", "surl.li", "u.to", "clck.ru", "tr.ee", "dub.sh", "short.io", "x.gd", "urlz.fr",
        )

        /** Places where anyone gets a name of their own under one that sounds trustworthy. */
        private val SHARED = listOf(
            "github.io", "gitlab.io", "pages.dev", "workers.dev", "web.app", "firebaseapp.com", "vercel.app", "netlify.app",
            "blogspot.com", "wordpress.com", "weebly.com", "wixsite.com", "webflow.io", "framer.app", "glitch.me", "herokuapp.com",
            "onrender.com", "azurewebsites.net", "r2.dev", "myshopify.com", "square.site", "godaddysites.com", "carrd.co", "ngrok.io",
            "ngrok-free.app", "trycloudflare.com", "duckdns.org", "s3.amazonaws.com",
        )

        /** Names that are copied most. The list is short on purpose: every entry can also cause a false alarm. */
        private val BRANDS = mapOf(
            "paypal" to "PayPal", "google" to "Google", "microsoft" to "Microsoft", "apple" to "Apple", "amazon" to "Amazon",
            "facebook" to "Facebook", "instagram" to "Instagram", "whatsapp" to "WhatsApp", "netflix" to "Netflix",
            "linkedin" to "LinkedIn", "telegram" to "Telegram", "spotify" to "Spotify", "dropbox" to "Dropbox", "ebay" to "eBay",
            "binance" to "Binance", "coinbase" to "Coinbase", "metamask" to "MetaMask", "revolut" to "Revolut", "klarna" to "Klarna",
            "icloud" to "iCloud", "outlook" to "Outlook", "fedex" to "FedEx", "steamcommunity" to "Steam", "roblox" to "Roblox",
        )

        private val DIGITS = mapOf('0' to 'o', '1' to 'l', '3' to 'e', '4' to 'a', '5' to 's')

        /** Cyrillic, Greek and Armenian letters that look like Latin ones. */
        private val LOOK_ALIKES = mapOf(
            'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'у' to 'y', 'х' to 'x', 'і' to 'i', 'ѕ' to 's', 'ј' to 'j',
            'ԁ' to 'd', 'һ' to 'h', 'ӏ' to 'l', 'ԛ' to 'q', 'ԝ' to 'w', 'в' to 'b', 'к' to 'k', 'м' to 'm', 'т' to 't', 'г' to 'r',
            'ο' to 'o', 'α' to 'a', 'ν' to 'v', 'ρ' to 'p', 'ι' to 'i', 'κ' to 'k', 'υ' to 'u', 'χ' to 'x', 'τ' to 't',
            'օ' to 'o', 'ո' to 'n', 'ս' to 'u', 'հ' to 'h', 'ց' to 'g', 'ı' to 'i', 'ɡ' to 'g', 'ɑ' to 'a', 'ł' to 'l', 'ø' to 'o',
        )
    }
}
