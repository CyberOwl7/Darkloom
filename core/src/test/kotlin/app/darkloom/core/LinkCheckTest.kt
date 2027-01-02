package app.darkloom.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCheckTest {
    private fun check(link: String) = checkNotNull(LinkCheck.of(link)) { "$link is not a link" }

    private fun assertFinds(risk: Risk, words: String, link: String) {
        val found = check(link)
        assertTrue("$link: $found", found.findings.any { it.risk == risk && words in it.text })
        assertEquals(link, risk, found.risk)
    }

    @Test fun ordinaryLinksAreQuiet() {
        for (link in listOf(
            "https://example.com", "https://www.bbc.co.uk/news?id=3#top", "https://play.google.com/store/apps", "https://amazon.de/dp/1",
            "https://login.microsoftonline.com/", "https://apple.news/x", "https://maps.app.goo.gle/x", "https://en.wikipedia.org/wiki/Apple",
            "HTTPS://EXAMPLE.COM/MENU", "https://example.com:443/", "https://example.com/?next=https://www.example.com/a",
        )) assertEquals(link, emptyList<Finding>(), check(link).findings)
    }

    @Test fun saysWhoseSiteItIs() {
        assertEquals("bbc.co.uk", check("https://www.bbc.co.uk/news").owner)
        assertEquals("example.com", check("https://a.b.example.com").owner)
        assertEquals("t.co", check("https://t.co/x").owner)
        assertEquals("someone.github.io", check("https://someone.github.io/x").owner)
    }

    /** Apps read these differently, so what is opened must not leave them a choice. */
    @Test fun opensExactlyWhatWasChecked() {
        for ((link, address) in listOf(
            "https:evil.com" to "https://evil.com/",
            "https:\\\\evil.com\\@good.com" to "https://evil.com/@good.com",
            "http://good.com\\@evil.com/" to "http://good.com/@evil.com/",
            "https://good.com@evil.com/a" to "https://evil.com/a",
            "https://good.com:pass@word@evil.com" to "https://evil.com/",
            "https://ev\til.co\nm/" to "https://evil.com/",
            "https://%65vil.com/" to "https://evil.com/",
            "https://evil。com/" to "https://evil.com/",
            "https://evil.com./" to "https://evil.com/",
            "https://evil.com?a b" to "https://evil.com/?a%20b",
            "https://evil.com/ü\u202E" to "https://evil.com/%C3%BC%E2%80%AE",
            "https://evil.com:0443/%41" to "https://evil.com/%41",
            "http://3232235777/" to "http://192.168.1.1/",
            "http://0xC0.0250.257" to "http://192.168.1.1/",
            "http://[::1]:8080/" to "http://[::1]:8080/",
            "www.example.com" to "https://www.example.com/",
            "example.com/menu" to "https://example.com/menu",
        )) assertEquals(link, address, check(link).address)
    }

    @Test fun refusesWhatCannotBeReadSafely() {
        for (link in listOf(
            "https://", "https:///?x", "https://a..b", "https://fa\u00DF.de", "https://a\u2100b.com", "https://evil.com:99999",
            "https://evil.com:x", "https://1.2.3.4.5", "https://256.256.256.256", "https://ev il.com", "https://[evil]/", "https://a%00.com",
        )) assertNull(link, check(link).address)
    }

    @Test fun namesMadeToDeceive() {
        assertFinds(Risk.DANGER, "leads to evil.com", "https://paypal.com@evil.com")
        assertFinds(Risk.DANGER, "almost like PayPal", "https://paypa1.com")
        assertFinds(Risk.DANGER, "almost like Microsoft", "https://rnicrosoft.com")
        assertFinds(Risk.DANGER, "almost like Google", "https://www.googel.com")
        assertFinds(Risk.DANGER, "almost like Netflix", "https://netfllx.com")
        assertFinds(Risk.DANGER, "almost like PayPal", "https://pаypal.com")
        assertFinds(Risk.DANGER, "almost like Apple", "https://xn--80ak6aa92e.com")
        assertFinds(Risk.DANGER, "belongs to secure-check.ru", "https://paypal.com.secure-check.ru")
        assertFinds(Risk.DANGER, "belongs to paypal-login.com", "https://paypal-login.com")
        assertFinds(Risk.DANGER, "belongs to evil.ru", "https://mybank.com.evil.ru")
    }

    @Test fun thingsToKnowFirst() {
        assertFinds(Risk.CAUTION, "not encrypted", "http://example.com")
        assertFinds(Risk.CAUTION, "short link", "https://bit.ly/abc")
        assertFinds(Risk.CAUTION, "number instead", "https://93.184.216.34/")
        assertFinds(Risk.CAUTION, "own network", "https://192.168.0.1/")
        assertFinds(Risk.CAUTION, "own network", "https://printer.local/")
        assertFinds(Risk.CAUTION, "Anyone can", "https://someone.github.io/")
        assertFinds(Risk.CAUTION, "program or app", "https://example.com/App.APK?x=1")
        assertFinds(Risk.CAUTION, "port, 8443", "https://example.com:8443/")
        assertFinds(Risk.CAUTION, "pass you on to evil.com", "https://example.com/go?url=https%3A%2F%2Fevil.com%2Fx")
        assertFinds(Risk.CAUTION, "pass you on to evil.com", "https://example.com/go?url=https%253A%252F%252Fevil.com")
        assertFinds(Risk.CAUTION, "shown as “bücher.de”", "https://bücher.de")
    }

    @Test fun otherTextIsNotALink() {
        for (text in listOf("Hello.World", "Hello world", "a@b.com", "12:30", "notes.txt", "ftp://example.com", "", "1.5", "See example.com today")) {
            assertNull(text, LinkCheck.of(text))
        }
    }
}
