package app.darkloom.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL

class UpdateTest {
    private val feed = URL("https://github.com/o/r/releases/latest/download/update.properties")
    private val hash = "a".repeat(64)
    private val file = """
        versionCode=10203
        versionName=1.2.3
        minSdk=34
        apk=Darkloom-1.2.3.apk
        size=5
        sha256=$hash
    """.trimIndent()

    @Test
    fun readsAnUpdateFile() {
        val apk = URL("https://github.com/o/r/releases/latest/download/Darkloom-1.2.3.apk")
        assertEquals(Update(10203, "1.2.3", 34, apk, 5, hash), parseUpdate(file, feed))
    }

    @Test
    fun refusesAnythingElse() {
        for (bad in listOf("", "<html>Sign in</html>", file.replace("size=5", ""), file.replace(hash, "abc"), file.replace("10203", "x"))) {
            assertThrows(IllegalArgumentException::class.java) { parseUpdate(bad, feed) }
        }
    }

    @Test
    fun offersOnlyNewerVersionsThePhoneCanRun() {
        val update = parseUpdate(file, feed)
        assertTrue(update.isFor(installedVersion = 10202, sdk = 34))
        assertFalse(update.isFor(installedVersion = 10203, sdk = 34))
        assertFalse(update.isFor(installedVersion = 10204, sdk = 34))
        assertFalse(update.isFor(installedVersion = 10202, sdk = 33))
    }

    @Test
    fun hashesWhatItCopies() {
        val out = ByteArrayOutputStream()
        val sum = "abc".byteInputStream().copyHashing(out, limit = 3) { }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", sum)
        assertEquals("abc", out.toString())
        assertThrows(IOException::class.java) { "abcd".byteInputStream().copyHashing(ByteArrayOutputStream(), 3) { } }
    }
}
