package app.darkloom.camera

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.darkloom.design.DarkloomTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuidesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var activity: ComponentActivity

    @After fun close() {
        if (::activity.isInitialized) onMain { activity.finish() }
    }

    @Test fun theRingFillsDuringANightPhotoAndThenGoesAway() {
        // Long enough that the picture is taken well before the end, also on a slow emulator.
        var wait by mutableStateOf<ShutterWait?>(ShutterWait(NightTimes(10_000, 30_000), SystemClock.uptimeMillis()))
        show {
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
                ShutterRing(wait, 0, isBusy = true, Modifier.size(200.dp))
            }
        }
        waitFor("The ring does not start") { amber(0.5f..0.75f) > 20 }
        assertEquals("The ring is already full", 0, amber(0.25f..0.48f))
        onMain { wait?.mayMove(SystemClock.uptimeMillis() - 20_000) }
        waitFor("The ring does not go on") { amber(0.25f..0.48f) > 20 }
        onMain { wait = null }
        // The busy piece takes over, which is never the whole ring.
        waitFor("The ring stays full") { amber(0.25f..0.48f) == 0 || amber(0.5f..0.75f) == 0 }
    }

    @Test fun chosenGuidesAreRemembered() {
        val settings = context.getSharedPreferences("guides-test", Context.MODE_PRIVATE)
        try {
            val first = GuideSettings(settings)
            assertEquals(Grid.OFF, first.grid)
            assertTrue(first.level && first.holding)
            first.grid = Grid.GOLDEN
            first.level = false
            first.holding = false
            val second = GuideSettings(settings)
            assertEquals(Grid.GOLDEN, second.grid)
            assertFalse(second.level || second.holding)
        } finally {
            settings.edit().clear().commit()
        }
    }

    @Test fun theSensorsSayHowThePhoneIsHeld() {
        lateinit var motion: Motion
        onMain { motion = Motion(context).apply { start(0) } }
        try {
            waitFor("The sensors are silent") { motion.tilt != null }
            onMain { motion.holdHere() }
            SystemClock.sleep(500)
            onMain { assertTrue("Turned ${motion.moved()} while lying still", motion.moved().length < 0.3f) }
        } finally {
            onMain { motion.stop() }
        }
    }

    /** How many amber pixels lie in this part of the screen's width, in the middle of its height. */
    private fun amber(part: ClosedFloatingPointRange<Float>): Int {
        val screen = instrumentation.uiAutomation.takeScreenshot()?.copy(Bitmap.Config.ARGB_8888, false) ?: return 0
        var count = 0
        for (x in (part.start * screen.width).toInt() until (part.endInclusive * screen.width).toInt() step 2) {
            for (y in screen.height * 3 / 10 until screen.height * 7 / 10 step 2) {
                val pixel = screen.getPixel(x, y)
                if (Color.red(pixel) > 200 && Color.green(pixel) in 140..210 && Color.blue(pixel) in 50..130) count++
            }
        }
        return count
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        val intent = Intent(context, ComponentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(intent) as ComponentActivity
        onMain { activity.setContent { DarkloomTheme(content) } }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun waitFor(failure: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError(failure)
            SystemClock.sleep(100)
        }
    }
}
