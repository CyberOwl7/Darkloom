package app.darkloom.search

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NoReportsTest {
    /** ML Kit can send its usage reports only through a "backend" listed on this service. */
    @Test fun mlKitHasNowhereToSendReports() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val service = context.packageManager.getServiceInfo(
            ComponentName(context, "com.google.android.datatransport.runtime.backends.TransportBackendDiscovery"),
            PackageManager.GET_META_DATA,
        )
        assertEquals(emptyList<String>(), service.metaData?.keySet().orEmpty().filter { it.startsWith("backend:") })
    }
}
