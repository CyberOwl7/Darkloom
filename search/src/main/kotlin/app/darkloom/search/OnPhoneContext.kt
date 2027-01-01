package app.darkloom.search

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import com.google.mlkit.common.MlKit
import java.util.concurrent.Executor

/**
 * What ML Kit sees instead of the app's own context. It reaches no other app, because ML Kit otherwise
 * reports each photo it reads to Google Play services. Its models are inside Darkloom and need no other app.
 */
internal class OnPhoneContext(base: Context) : ContextWrapper(base) {
    private val noProviders = ContentResolver.wrap(NoProvider())

    private fun isOurs(service: Intent) = (service.component?.packageName ?: service.`package`) == packageName

    // ML Kit keeps this one, so it must not lead back to the real context.
    override fun getApplicationContext(): Context = this

    // ML Kit asks Play services for the address of its service through this.
    override fun getContentResolver(): ContentResolver = noProviders

    override fun createAttributionContext(attributionTag: String?): Context =
        OnPhoneContext(super.createAttributionContext(attributionTag))

    override fun bindService(service: Intent, connection: ServiceConnection, flags: Int) =
        isOurs(service) && super.bindService(service, connection, flags)

    override fun bindService(service: Intent, connection: ServiceConnection, flags: BindServiceFlags) =
        isOurs(service) && super.bindService(service, connection, flags)

    override fun bindService(service: Intent, flags: Int, executor: Executor, connection: ServiceConnection) =
        isOurs(service) && super.bindService(service, flags, executor, connection)

    override fun bindService(service: Intent, flags: BindServiceFlags, executor: Executor, connection: ServiceConnection) =
        isOurs(service) && super.bindService(service, flags, executor, connection)

    companion object {
        private var started = false

        /** Starts ML Kit, whose own start at launch is removed in the manifest. */
        @Synchronized
        fun startMlKit(context: Context) {
            if (started) return
            MlKit.initialize(OnPhoneContext(context.applicationContext))
            started = true
        }
    }
}

/** Answers every question with nothing. */
private class NoProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?) = Bundle()
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, columns: Array<String>?, where: String?, values: Array<String>?, order: String?) = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0
}
