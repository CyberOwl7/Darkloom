package app.darkloom.camera

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The ring around the shutter button. It fills up during a night photo and a countdown. A night photo has a small gap
 * where the phone may move again. When the camera is busy for an unknown time, a short piece goes round instead.
 */
@Composable
internal fun ShutterRing(wait: ShutterWait?, countdownSeconds: Int, isBusy: Boolean, modifier: Modifier = Modifier) {
    var part by remember { mutableFloatStateOf(0f) }
    var mark by remember { mutableStateOf<Float?>(null) }
    val shown = remember { Animatable(0f) }
    LaunchedEffect(wait, countdownSeconds) {
        if (wait == null && countdownSeconds == 0) {
            // A stopped countdown did not get anywhere, so only a photo fills the ring.
            if (mark != null) animate(part, 1f, animationSpec = tween(180)) { value, _ -> part = value }
            shown.animateTo(0f, tween(250))
            mark = null
            return@LaunchedEffect
        }
        part = 0f
        mark = wait?.times?.holdShare
        shown.snapTo(1f)
        val start = SystemClock.uptimeMillis()
        while (true) {
            withFrameMillis {
                val now = SystemClock.uptimeMillis()
                part = wait?.part(now) ?: ((now - start) / (countdownSeconds * 1000f)).coerceAtMost(1f)
            }
        }
    }
    // Most photos are ready before anyone could wonder.
    var isSlow by remember { mutableStateOf(false) }
    LaunchedEffect(isBusy) {
        isSlow = false
        if (isBusy) {
            delay(350)
            isSlow = true
        }
    }
    val spin = if (isSlow && wait == null) {
        rememberInfiniteTransition(label = "busy").animateFloat(
            0f, 360f, infiniteRepeatable(tween(1_000, easing = LinearEasing)), label = "busy",
        )
    } else {
        null
    }
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val thick = 4.dp.toPx()
        val corner = Offset(thick / 2, thick / 2)
        val box = Size(size.width - thick, size.height - thick)
        val line = Stroke(thick, cap = StrokeCap.Round)
        val faded = if (spin != null) 1f else shown.value
        drawCircle(lerp(Color.White, Color(0xFF6B6B6B), faded), box.width / 2, style = Stroke(thick))
        if (spin != null) {
            drawArc(accent, spin.value - 90, 70f, false, corner, box, style = line)
        } else if (shown.value > 0) {
            drawArc(accent, -90f, 360 * part, false, corner, box, alpha = shown.value, style = line)
            mark?.takeIf { it in 0.05f..0.95f }?.let {
                drawArc(Color.Black, 360 * it - 93, 6f, false, corner, box, alpha = shown.value, style = Stroke(thick + 1.dp.toPx()))
            }
        }
    }
}
