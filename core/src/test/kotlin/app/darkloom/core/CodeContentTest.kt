package app.darkloom.core

import app.darkloom.core.CodeContent.AppLink
import app.darkloom.core.CodeContent.Email
import app.darkloom.core.CodeContent.Message
import app.darkloom.core.CodeContent.Phone
import app.darkloom.core.CodeContent.Security
import app.darkloom.core.CodeContent.Text
import app.darkloom.core.CodeContent.Web
import app.darkloom.core.CodeContent.Wifi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeContentTest {
    private fun read(text: String) = CodeContent.of(text)

    @Test fun readsEachKind() {
        assertEquals("https://example.com/", (read("https://example.com") as Web).check.address)
        assertEquals(Phone("+49 30 123"), read("tel:+49 30 123"))
        assertEquals(Message("+4930123", "Hi: there"), read("SMSTO:+4930123:Hi: there"))
        assertEquals(Message("123456", ""), read("sms:123456?body=x"))
        assertEquals(Email("a@b.com", "mailto:a@b.com?subject=x"), read("mailto:a@b.com?subject=x"))
        assertEquals(Email("a@b.com", "mailto:a@b.com"), read("a@b.com"))
        assertEquals(AppLink("geo:52.5,13.4", "geo", canOpen = true), read("geo:52.5,13.4"))
        for (text in listOf("Hello", "Note: buy milk", "Room:12", "", "BEGIN:VCARD\nFN:A\nEND:VCARD")) assertEquals(Text(text), read(text))
    }

    @Test fun readsWifi() {
        assertEquals(Wifi("Home", "pass word", Security.WPA2, false), read("WIFI:T:WPA;S:Home;P:pass word;;"))
        assertEquals(Wifi("a;b:c\\", "p\"", Security.WPA3, true), read("WIFI:S:a\\;b\\:c\\\\;T:SAE;P:p\\\";H:true;;"))
        assertEquals(Wifi("Guest", null, Security.OPEN, false), read("WIFI:T:nopass;S:Guest;;"))
        assertEquals(Wifi("Old", "12345", Security.OTHER, false), read("WIFI:T:WEP;S:Old;P:12345"))
        assertEquals(Text("WIFI:T:WPA;;"), read("WIFI:T:WPA;;"))
    }

    @Test fun nothingHarmfulCanBeOpened() {
        for (link in listOf("javascript:alert(1)", "intent://x#Intent;scheme=http;end", "file:///sdcard/a", "content://a/b", "data:text/html,x")) {
            assertFalse(link, (read(link) as AppLink).canOpen)
        }
        // Dialling these can change settings.
        assertEquals(Text("tel:*#06#"), read("tel:*#06#"))
        assertEquals(Text("tel:**21*123#"), read("tel:**21*123#"))
    }

    @Test fun secretsAreKnown() {
        assertTrue(read("WIFI:T:WPA;S:Home;P:12345678;;").isSecret)
        assertTrue(read("otpauth://totp/A?secret=B").isSecret)
        assertFalse(read("https://example.com").isSecret)
    }
}
