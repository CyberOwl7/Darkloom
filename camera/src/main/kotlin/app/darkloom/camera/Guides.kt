package app.darkloom.camera

import android.content.SharedPreferences
import android.os.SystemClock
import android.view.Surface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.darkloom.design.Shade
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Lines over the picture that help to compose it. */
internal enum class Grid(val label: String) {
    OFF("Off"), THIRDS("Thirds"), GOLDEN("Golden"), DIAGONALS("Diagonals"), CENTRE("Centre")
}

/** Which guides the user wants. Remembered, because nobody chooses them anew for each photo. */
internal class GuideSettings(private val settings: SharedPreferences) {
    private var chosenGrid by mutableStateOf(Grid.entries.find { it.name == settings.getString(GRID, null) } ?: Grid.OFF)
    private var showsLevel by mutableStateOf(settings.getBoolean(LEVEL, true))
    private var showsHolding by mutableStateOf(settings.getBoolean(HOLDING, true))

    var grid: Grid
        get() = chosenGrid
        set(value) {
            chosenGrid = value
            settings.edit().putString(GRID, value.name).apply()
        }

    /** The lines that show whether the phone is straight. */
    var level: Boolean
        get() = showsLevel
        set(value) {
            showsLevel = value
            settings.edit().putBoolean(LEVEL, value).apply()
        }

    /** The small phone that shows how to hold the real one. */
    var holding: Boolean
        get() = showsHolding
        set(value) {
            showsHolding = value
            settings.edit().putBoolean(HOLDING, value).apply()
        }

    private companion object {
        const val GRID = "grid"
        const val LEVEL = "level"
        const val HOLDING = "holdingGuide"
    }
}

/** The sensors run only while the camera is in front and a guide needs them. */
@Composable
internal fun rememberMotion(isNeeded: Boolean): Motion {
    val context = LocalContext.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val motion = remember { Motion(context) }
    LifecycleResumeEffect(motion, isNeeded, configuration) {
        if (isNeeded) motion.start(view.display?.rotation ?: Surface.ROTATION_0)
        onPauseOrDispose { motion.stop() }
    }
    return motion
}

/** The dark edges keep a line visible in front of white. */
private fun DrawScope.guideLine(from: Offset, to: Offset, colour: Color = Color.White, alpha: Float = 1f, width: Dp = 1.dp) {
    drawLine(Color.Black, from, to, (width + 2.dp).toPx(), StrokeCap.Round, alpha = alpha * 0.3f)
    drawLine(colour, from, to, width.toPx(), StrokeCap.Round, alpha = alpha)
}

/** Lines over the picture itself, not over the black bars beside it. */
@Composable
internal fun GridLines(grid: Grid, mode: CameraMode) {
    Canvas(Modifier.fillMaxSize()) {
        val longOverShort = if (mode == CameraMode.PHOTO) 4f / 3f else 16f / 9f
        val wideOverHigh = if (size.width > size.height) longOverShort else 1 / longOverShort
        val width = minOf(size.width, size.height * wideOverHigh)
        val height = width / wideOverHigh
        val picture = Rect(Offset((size.width - width) / 2, (size.height - height) / 2), Size(width, height))
        fun line(from: Offset, to: Offset) = guideLine(from, to, alpha = 0.8f)
        fun cross(part: Float) {
            val x = picture.left + width * part
            val y = picture.top + height * part
            line(Offset(x, picture.top), Offset(x, picture.bottom))
            line(Offset(picture.left, y), Offset(picture.right, y))
        }
        when (grid) {
            Grid.OFF -> Unit
            Grid.THIRDS -> listOf(1 / 3f, 2 / 3f).forEach(::cross)
            Grid.GOLDEN -> listOf(0.382f, 0.618f).forEach(::cross)
            Grid.CENTRE -> cross(0.5f)
            Grid.DIAGONALS -> {
                line(picture.topLeft, picture.bottomRight)
                line(picture.topRight, picture.bottomLeft)
            }
        }
    }
}

/**
 * Shows whether the phone is straight. The long line stays level with the ground, and the short one moves up and down
 * as the camera looks up or down. A phone that looks straight down gets two crosses to bring together. Each turns
 * amber when it is right, then fades away until it is needed again.
 */
@Composable
internal fun LevelLines(motion: Motion, canTick: Boolean) {
    val haptics = LocalHapticFeedback.current
    val accent = MaterialTheme.colorScheme.primary
    val words = MaterialTheme.typography.labelMedium.copy(color = Color.White, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    var isStraight by remember { mutableStateOf(false) }
    var isPlumb by remember { mutableStateOf(false) }
    /** Far from level is meant that way, so the lines stay out of the picture. */
    val isNear by remember(motion) {
        derivedStateOf { motion.tilt?.let { if (it.isFlat) abs(it.lean) > NEARLY_FLAT else abs(it.roll) < NEARLY_LEVEL } == true }
    }
    LaunchedEffect(motion) {
        snapshotFlow { motion.tilt }.collect { tilt ->
            isStraight = tilt != null && isLevel(if (tilt.isFlat) tilt.fromFlat else tilt.roll, isStraight)
            isPlumb = tilt != null && !tilt.isFlat && isLevel(tilt.lean, isPlumb)
        }
    }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(isNear, isStraight) {
        if (isNear && isStraight) {
            if (canTick) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            alpha.animateTo(1f, tween(120))
            delay(1_200)
        }
        alpha.animateTo(if (isNear && !isStraight) 1f else 0f, tween(300))
    }
    val colour = if (isStraight) accent else Color.White
    Canvas(Modifier.fillMaxSize()) {
        if (alpha.value == 0f) return@Canvas
        val tilt = motion.tilt ?: return@Canvas
        if (tilt.isFlat) {
            crosses(tilt, colour, alpha.value)
            return@Canvas
        }
        val reach = size.minDimension * 0.24f
        val gap = 16.dp.toPx()
        val quarterTurn = tilt.quarter * 90f
        // The marks belong to the picture, the lines to the world.
        rotate(-quarterTurn) {
            for (side in listOf(-1, 1)) {
                guideLine(center + Offset(side * (reach + 8.dp.toPx()), 0f), center + Offset(side * (reach + 20.dp.toPx()), 0f), colour, alpha.value, 2.dp)
            }
        }
        rotate(-quarterTurn - tilt.roll) {
            for (side in listOf(-1, 1)) {
                guideLine(center + Offset(side * gap, 0f), center + Offset(side * reach, 0f), colour, alpha.value, 2.dp)
            }
            if (abs(tilt.lean) < NEARLY_PLUMB) {
                // Where the horizon is: above the middle when the camera looks down.
                val y = -tilt.lean * 4.dp.toPx()
                val half = 9.dp.toPx()
                guideLine(center + Offset(-half, y), center + Offset(half, y), if (isPlumb) accent else Color.White, alpha.value, 2.dp)
            }
        }
        rotate(-quarterTurn) {
            val text = measurer.measure("%.1f°".format(abs(tilt.roll)), words)
            val place = center + Offset(-text.size.width / 2f, NEARLY_PLUMB * 4.dp.toPx() + 6.dp.toPx())
            drawRoundRect(
                Color.Black, place - Offset(8.dp.toPx(), 2.dp.toPx()),
                Size(text.size.width + 16.dp.toPx(), text.size.height + 4.dp.toPx()),
                CornerRadius(12.dp.toPx()), alpha = alpha.value * 0.45f,
            )
            drawText(text, colour, place, alpha.value)
        }
    }
}

private fun DrawScope.crosses(tilt: Tilt, colour: Color, alpha: Float) {
    val arm = 14.dp.toPx()
    fun cross(at: Offset, colour: Color, width: Dp) {
        guideLine(at - Offset(arm, 0f), at + Offset(arm, 0f), colour, alpha, width)
        guideLine(at - Offset(0f, arm), at + Offset(0f, arm), colour, alpha, width)
    }
    cross(center, Color.White, 1.dp)
    // Like the bubble in a spirit level, it goes to the side that is too high.
    cross(center + Offset(tilt.right, -tilt.top) * 5.dp.toPx(), colour, 2.dp)
}

/**
 * A small phone in 3D that moves like the real one, and the outline it should fit in. It appears only when something
 * would help: always while a night photo is taken, otherwise when [adviceFor] has something to say.
 */
@Composable
internal fun HoldGuide(model: CameraModel, motion: Motion, modifier: Modifier = Modifier) {
    val recording = model.recordingState == RecordingState.RECORDING
    val holding = when {
        model.mode == CameraMode.VIDEO -> if (recording) Holding.VIDEO else Holding.PHOTO
        model.sceneMode == SceneMode.NIGHT && model.isAutomatic(SceneMode.NIGHT) -> Holding.NIGHT
        model.seesPortrait -> Holding.PORTRAIT
        else -> Holding.PHOTO
    }
    var shown by remember { mutableStateOf<Patience.Shown?>(null) }
    LaunchedEffect(motion, holding, model.takingPhoto) {
        shown = null
        // The phone may move for a moment after the user pressed something.
        if (holding == Holding.PHOTO || model.takingPhoto) return@LaunchedEffect
        val patience = Patience()
        while (true) {
            delay(60)
            val tilt = motion.tilt ?: continue
            val advice = adviceFor(holding, tilt, motion.shake.turn, motion.shake.jitter, patience.current)
            shown = patience.update(advice, SystemClock.uptimeMillis())
        }
    }
    LaunchedEffect(model.holdStill) { if (model.holdStill) motion.holdHere() }

    val card = when {
        model.holdStill -> GuideCard(if (model.canMove) "You can move now" else "Hold still", null, model.canMove)
        else -> shown?.let { GuideCard(if (it.isDone) "That's it" else it.advice.text, it.advice, it.isDone) }
    }
    // Keeps its words while it fades away.
    var last by remember { mutableStateOf<GuideCard?>(null) }
    if (card != null) last = card
    AnimatedVisibility(
        card != null, modifier,
        enter = fadeIn() + scaleIn(initialScale = 0.9f), exit = fadeOut() + scaleOut(targetScale = 0.9f),
    ) { last?.let { HoldCard(it, motion) } }
}

private data class GuideCard(val text: String, val advice: Advice?, val isDone: Boolean)

@Composable
private fun HoldCard(card: GuideCard, motion: Motion) {
    val quarter by remember(motion) { derivedStateOf { motion.tilt?.quarter ?: 0 } }
    // It is square, so it can turn in place to be read from any side. The shortest way round, never three quarters.
    var turned by remember { mutableStateOf(-quarter * 90f) }
    LaunchedEffect(quarter) { turned += Math.floorMod(-quarter * 90 - turned.toInt() + 180, 360) - 180 }
    val angle by animateFloatAsState(turned, tween(250), label = "turn")
    val side = 148.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    Column(
        Modifier.padding(8.dp).graphicsLayer { rotationZ = angle }.size(side).background(Shade, MaterialTheme.shapes.large).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        PhonePicture(card, motion, Modifier.fillMaxWidth().weight(1f))
        Text(
            card.text, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (card.isDone) MaterialTheme.colorScheme.primary else Color.White,
            textAlign = TextAlign.Center, maxLines = 2, style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun PhonePicture(card: GuideCard, motion: Motion, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    // Shows the movement to make, again and again, from how the phone is to how it should be.
    val show by rememberInfiniteTransition(label = "show").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1_500, easing = LinearEasing)), label = "movement",
    )
    Canvas(modifier) {
        val scale = size.minDimension / 1.75f
        fun path(points: FloatArray) = Path().apply {
            for (i in points.indices step 2) {
                val x = center.x + points[i] * scale
                val y = center.y + points[i + 1] * scale
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        val tilt = motion.tilt ?: Tilt(0, 0f, 0f, 0f, 0f)
        val quarterTurn = tilt.quarter * 90f
        val goal = Pose.of(0f, quarterTurn)
        val isSteadying = card.advice == null || card.advice == Advice.STEADY || card.advice == Advice.SLOWER
        // A trembling hand turns the phone by less than a degree, so it is shown larger.
        val pose = when {
            card.advice == null -> goal.turned((motion.moved() * 7f).atMost(0.6f))
            isSteadying -> goal.turned((motion.shake.trembling * 0.5f).atMost(0.6f))
            else -> Pose.of(tilt.lean.coerceIn(-50f, 50f), quarterTurn + tilt.roll * 2)
        }
        val fits = card.isDone
        drawPath(
            path(PhoneShape.outline(goal)), if (fits) accent else Color.White, if (fits) 1f else 0.6f,
            Stroke(1.5.dp.toPx(), pathEffect = if (fits) null else PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
        )
        for (face in PhoneShape.faces(pose)) {
            val colour = when (face.part) {
                PhoneShape.Part.SIDE, PhoneShape.Part.FRONT -> Color.White.dimmed(0.25f + 0.6f * face.light)
                PhoneShape.Part.SCREEN -> if (fits) accent.dimmed(0.45f) else Color(0xFF1A1A1A)
                PhoneShape.Part.CAMERA -> Color.White.dimmed(0.4f)
            }
            drawPath(path(face.points), colour)
        }
        if (!fits && !isSteadying) {
            val part = FastOutSlowInEasing.transform((show * 1.4f).coerceAtMost(1f))
            val between = Pose.of(tilt.lean * (1 - part), quarterTurn + tilt.roll * 2 * (1 - part))
            drawPath(path(PhoneShape.outline(between)), accent, 1 - show * show, Stroke(2.dp.toPx()))
        }
    }
}

private fun Vec3.atMost(longest: Float) = if (length > longest) this * (longest / length) else this

private fun Color.dimmed(by: Float) = Color(red * by, green * by, blue * by)

/** Degrees from straight within which someone probably wants it straight. */
private const val NEARLY_LEVEL = 15f
private const val NEARLY_PLUMB = 12f
private const val NEARLY_FLAT = 78f
