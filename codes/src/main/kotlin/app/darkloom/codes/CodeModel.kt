package app.darkloom.codes

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkloom.codes.CodeHistory.Companion.with
import app.darkloom.core.CodeContent
import app.darkloom.engine.LivePicture
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/** A code's [text] and what it means. */
internal class Code(val text: String) {
    val content = CodeContent.of(text)
}

/** Reads QR codes and keeps the user's choices about them. The app has one. Use it on the main thread, except [read]. */
class CodeModel(context: Context) {
    private val settings = context.getSharedPreferences("codes", Context.MODE_PRIVATE)
    private val history = CodeHistory(File(context.filesDir, "codes.json"))
    private val reader = QrReader()
    private val main = MainScope()
    /** One thing at a time, so that an older list never replaces a newer one. */
    private val disk = CoroutineScope(Dispatchers.IO.limitedParallelism(1))

    var isOn by mutableStateOf(settings.getBoolean(ON, true))
        private set
    /** Whether the user sees where a link leads before it opens. */
    var checksLinks by mutableStateOf(settings.getBoolean(CHECKS, true))
        private set
    var keepsHistory by mutableStateOf(settings.getBoolean(KEEPS, false))
        private set

    /** The code in front of the camera. */
    internal var inView by mutableStateOf<Code?>(null)
        private set
    internal var seenMs by mutableLongStateOf(0L)
        private set
    /** The code whose details are open. */
    internal var open by mutableStateOf<Code?>(null)
        private set
    internal var past by mutableStateOf<List<PastCode>>(emptyList())
        private set
    val hasHistory get() = past.isNotEmpty()
    var showsHistory by mutableStateOf(false)

    init {
        disk.launch {
            val saved = history.load()
            main.launch { past = saved.filter { old -> past.none { it.text == old.text } }.let { past + it } }
        }
    }

    fun turnOn(value: Boolean) {
        isOn = value
        if (!value) inView = null
        settings.edit().putBoolean(ON, value).apply()
    }

    fun checkLinks(value: Boolean) {
        checksLinks = value
        settings.edit().putBoolean(CHECKS, value).apply()
    }

    /** Turning it off keeps what is there, because the user can clear that in the history itself. */
    fun keepHistory(value: Boolean) {
        keepsHistory = value
        settings.edit().putBoolean(KEEPS, value).apply()
    }

    /** Called in the background, for one picture at a time. */
    fun read(picture: LivePicture) {
        if (!isOn) return
        val text = reader.read(picture.greys, picture.width, picture.height) ?: return
        main.launch { see(text) }
    }

    private fun see(text: String) {
        if (!isOn || open != null) return
        val now = SystemClock.uptimeMillis()
        // With two codes in view, the button must not change into the other one under the user's finger.
        if (inView != null && inView?.text != text && now - seenMs < OTHER_CODE_MS) return
        if (inView?.text != text) inView = Code(text)
        seenMs = now
    }

    internal fun lose() {
        inView = null
    }

    /** Shows the details of [code], or returns the link to open at once if the user wants no check. */
    internal fun choose(code: Code): String? {
        if (keepsHistory && !code.content.isSecret) change(past.with(PastCode(code.text, System.currentTimeMillis())))
        val link = (code.content as? CodeContent.Web)?.check?.address
        if (link != null && !checksLinks) return link
        open = code
        return null
    }

    internal fun openAgain(old: PastCode) {
        open = Code(old.text)
    }

    /** Closes a code's details and forgets the code in view. */
    fun close() {
        open = null
        inView = null
    }

    internal fun forget(code: PastCode) = change(past - code)

    internal fun forgetAll() {
        change(emptyList())
        showsHistory = false
    }

    private fun change(codes: List<PastCode>) {
        past = codes
        disk.launch {
            try {
                history.save(codes)
            } catch (e: IOException) {
                Log.w("CodeModel", "The history was not saved", e)
            }
        }
    }

    private companion object {
        const val ON = "on"
        const val CHECKS = "checksLinks"
        const val KEEPS = "keepsHistory"
        const val OTHER_CODE_MS = 1_000L
    }
}
