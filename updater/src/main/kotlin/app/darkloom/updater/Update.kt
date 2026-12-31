package app.darkloom.updater

import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import java.util.Properties

/** A published build, as described by the `update.properties` file that `tools/publish.py` puts beside it. */
internal data class Update(
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val apk: URL,
    val size: Long,
    val sha256: String,
) {
    fun isFor(installedVersion: Long, sdk: Int) = versionCode > installedVersion && sdk >= minSdk
}

/** Reads the file found at [feed]. Throws [IllegalArgumentException] when it is not an update file. */
internal fun parseUpdate(text: String, feed: URL): Update {
    val values = Properties().apply { load(text.reader()) }
    fun value(name: String) = requireNotNull(values.getProperty(name)?.trim()) { "$name is missing" }
    return Update(
        versionCode = value("versionCode").toLong(),
        versionName = value("versionName"),
        minSdk = value("minSdk").toInt(),
        // The APK sits beside the update file, so the same file works wherever the two are hosted.
        apk = URL(feed, value("apk")),
        size = value("size").toLong().also { require(it > 0) { "size is $it" } },
        sha256 = value("sha256").lowercase().also { require(it.length == 64) { "sha256 is not a SHA-256" } },
    )
}

/** Copies this stream to [out] and returns the SHA-256 of what was copied. Stops once more than [limit] bytes arrive. */
internal fun InputStream.copyHashing(out: OutputStream, limit: Long, onProgress: (Long) -> Unit): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var copied = 0L
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        copied += count
        if (copied > limit) throw java.io.IOException("The download is larger than expected")
        digest.update(buffer, 0, count)
        out.write(buffer, 0, count)
        onProgress(copied)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
