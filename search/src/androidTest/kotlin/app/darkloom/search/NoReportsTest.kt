package app.darkloom.search

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NoReportsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** ML Kit can send its usage reports only through a "backend" listed on this service. */
    @Test fun mlKitHasNowhereToSendReports() {
        val service = context.packageManager.getServiceInfo(
            ComponentName(context, "com.google.android.datatransport.runtime.backends.TransportBackendDiscovery"),
            PackageManager.GET_META_DATA,
        )
        assertEquals(emptyList<String>(), service.metaData?.keySet().orEmpty().filter { it.startsWith("backend:") })
    }

    /** Started any other way, ML Kit would hold the app's own context and could reach Play services. */
    @Test fun mlKitDoesNotStartByItself() {
        assertNull(context.packageManager.resolveContentProvider("${context.packageName}.mlkitinitprovider", 0))
    }

    @Test fun mlKitCannotReachPlayServices() {
        val closed = OnPhoneContext(context)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) = Unit
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        // The settings app stands in for Play services, which not every phone has.
        val elsewhere = Intent("test").setPackage("com.android.settings")
        assertSame(closed, closed.applicationContext)
        assertFalse(closed.bindService(elsewhere, connection, Context.BIND_AUTO_CREATE))
        assertFalse(closed.bindService(elsewhere, Context.BIND_AUTO_CREATE, context.mainExecutor, connection))
        assertEquals(true, closed.contentResolver.call("settings", "GET_global", "device_name", null)?.isEmpty)
    }
}
