package app.darkloom

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.darkloom.core.Look

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) { EngineLab() }
            }
        }
    }
}

private val TABS = listOf("Camera", "Photo", "Video", "Check")

/** The stage 1 test screen: one set of sliders drives the camera, a photo and a video. */
@Composable
private fun EngineLab() {
    var tab by remember { mutableIntStateOf(0) }
    var look by remember { mutableStateOf(Look.TEST) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        PrimaryTabRow(selectedTabIndex = tab) {
            TABS.forEachIndexed { i, title ->
                Tab(selected = tab == i, onClick = { tab = i }, text = { Text(title) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when (tab) {
                0 -> CameraTab(look)
                1 -> PhotoTab(look)
                2 -> VideoTab(look)
                else -> CheckTab()
            }
        }
        if (tab != 3) LookSliders(look) { look = it }
    }
}

@Composable
private fun LookSliders(look: Look, onChange: (Look) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        LookSlider("Exposure", look.exposure, -2f..2f) { onChange(look.copy(exposure = it)) }
        LookSlider("Warmth", look.temperature) { onChange(look.copy(temperature = it)) }
        LookSlider("Tint", look.tint) { onChange(look.copy(tint = it)) }
        LookSlider("Contrast", look.contrast) { onChange(look.copy(contrast = it)) }
        LookSlider("Colour", look.saturation) { onChange(look.copy(saturation = it)) }
        Row {
            TextButton(onClick = { onChange(Look.TEST) }) { Text("Test look") }
            TextButton(onClick = { onChange(Look.NEUTRAL) }) { Text("No look") }
        }
    }
}

@Composable
private fun LookSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = -1f..1f,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(80.dp), style = MaterialTheme.typography.labelMedium)
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
    }
}
