package app.darkloom.updater

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration.Companion.days

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val update: Update) : UpdateState
    data class Downloading(val progress: Float) : UpdateState

    /** Android is asking the user, or replacing the app. */
    data object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Finds, downloads and installs newer builds. A check only fetches one small public file and sends nothing about the
 * user. Android itself refuses an update that is not signed with the same key as the installed app.
 */
class UpdateModel(app: Application) : AndroidViewModel(app) {
    internal var state by mutableStateOf<UpdateState>(UpdateState.Idle)
        private set
    private val saved = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val installer = app.packageManager.packageInstaller
    private var job: Job? = null

    private val results = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onInstallResult(intent)
    }

    init {
        app.registerReceiver(results, IntentFilter(ACTION_RESULT), Context.RECEIVER_NOT_EXPORTED)
    }

    override fun onCleared() = getApplication<Application>().unregisterReceiver(results)

    /** Looks for an update at most once a day, and speaks up only for a version the user has not already put off. */
    fun checkQuietly(feed: String) {
        val now = System.currentTimeMillis()
        // The clock may have been set back since the last check, which would otherwise stop checks for a long time.
        if (state != UpdateState.Idle || now - saved.getLong(LAST_CHECK, 0) in 0 until 1.days.inWholeMilliseconds) return
        job = viewModelScope.launch {
            try {
                val update = find(feed)
                saved.edit().putLong(LAST_CHECK, now).apply()
                if (update != null && update.versionCode != saved.getLong(PUT_OFF, 0) && state == UpdateState.Idle) {
                    state = UpdateState.Available(update)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "No update check: $e")
            }
        }
    }

    fun check(feed: String) = attempt("Couldn't check for updates. Check your internet connection and try again.") {
        state = UpdateState.Checking
        state = find(feed)?.let(UpdateState::Available) ?: UpdateState.UpToDate
    }

    internal fun install(update: Update) = attempt("The update couldn't be downloaded. Try again later.") {
        state = UpdateState.Downloading(0f)
        val id = withContext(Dispatchers.IO) { download(update) }
        state = UpdateState.Installing
        val intent = Intent(ACTION_RESULT).setPackage(getApplication<Application>().packageName)
        // Android adds the result to this intent, so it has to be mutable.
        val sender = PendingIntent.getBroadcast(
            getApplication(), id, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        installer.openSession(id).use { it.commit(sender.intentSender) }
    }

    /** Closes the message. Stops a download, and does not offer the same version unasked again. */
    internal fun dismiss() {
        (state as? UpdateState.Available)?.let { saved.edit().putLong(PUT_OFF, it.update.versionCode).apply() }
        job?.cancel()
        state = UpdateState.Idle
    }

    private fun attempt(failure: String, block: suspend () -> Unit) {
        job?.cancel()
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, failure, e)
                state = UpdateState.Failed(failure)
            }
        }
    }

    private suspend fun find(feed: String): Update? = withContext(Dispatchers.IO) {
        val url = URL(feed)
        val update = parseUpdate(open(url) { it.inputStream.bufferedReader().readText() }, url)
        val app = getApplication<Application>()
        val installed = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
        update.takeIf { it.isFor(installed, Build.VERSION.SDK_INT) }
    }

    /** Downloads straight into an install session, which Android keeps out of reach of other apps. Returns its id. */
    private suspend fun download(update: Update): Int {
        // Left over from a download that was cut off when the app was closed.
        for (old in installer.mySessions) runCatching { installer.abandonSession(old.sessionId) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(getApplication<Application>().packageName)
            setSize(update.size)
        }
        val id = installer.createSession(params)
        try {
            val context = currentCoroutineContext()
            installer.openSession(id).use { session ->
                val hash = open(update.apk) { connection ->
                    session.openWrite("darkloom.apk", 0, update.size).use { out ->
                        connection.inputStream.copyHashing(out, update.size) { copied ->
                            context.ensureActive()
                            state = UpdateState.Downloading(copied.toFloat() / update.size)
                        }.also { session.fsync(out) }
                    }
                }
                if (hash != update.sha256) throw IOException("Expected SHA-256 ${update.sha256}, got $hash")
            }
            return id
        } catch (e: Throwable) {
            installer.abandonSession(id)
            throw e
        }
    }

    private fun <T> open(url: URL, read: (HttpURLConnection) -> T): T {
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        // The default names the phone's model and Android version.
        connection.setRequestProperty("User-Agent", "Darkloom")
        try {
            if (connection.responseCode != 200) throw IOException("$url answered ${connection.responseCode}")
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun onInstallResult(intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val question = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
                getApplication<Application>().startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // Android closes the app to replace it, so this is rarely seen.
            PackageInstaller.STATUS_SUCCESS -> state = UpdateState.Idle
            // The user said no.
            PackageInstaller.STATUS_FAILURE_ABORTED -> state = UpdateState.Idle
            else -> {
                Log.w(TAG, "Install failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                state = UpdateState.Failed(
                    when (status) {
                        PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space for the update."
                        PackageInstaller.STATUS_FAILURE_CONFLICT ->
                            "This copy of Darkloom was signed with a different key, so it can't be updated."
                        else -> "Android couldn't install the update."
                    },
                )
            }
        }
    }

    private companion object {
        const val TAG = "Updater"
        const val ACTION_RESULT = "app.darkloom.updater.RESULT"
        const val LAST_CHECK = "lastCheck"
        const val PUT_OFF = "putOff"
    }
}
