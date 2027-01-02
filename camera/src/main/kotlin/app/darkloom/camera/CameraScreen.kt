package app.darkloom.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.ImageCapture
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.darkloom.design.Choice
import app.darkloom.design.EmptyState
import app.darkloom.design.PillSwitch
import app.darkloom.design.RecordRed
import app.darkloom.design.RoundButton
import app.darkloom.design.Shade
import app.darkloom.design.pressable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * [overLockScreen] shows no photos from before, because anyone may be holding the phone. [found] is for what
 * [CameraModel.reader] finds, and lies under the picture. [moreControls] are added to the camera controls.
 */
@Composable
fun CameraScreen(
    model: CameraModel,
    onOpenGallery: () -> Unit,
    overLockScreen: Boolean = false,
    moreControls: List<ControlRow> = emptyList(),
    found: @Composable () -> Unit = {},
) {
    var allowed by remember { mutableStateOf(model.isAllowed(Manifest.permission.CAMERA)) }
    // Covers permission being turned on in Android's settings.
    LifecycleResumeEffect(model) {
        allowed = model.isAllowed(Manifest.permission.CAMERA)
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (allowed) {
            OpenCamera(model, onOpenGallery, overLockScreen, moreControls, found)
        } else {
            AskForCamera(onAnswer = { allowed = it }, onOpenGallery)
        }
    }
}

@Composable
private fun AskForCamera(onAnswer: (Boolean) -> Unit, onOpenGallery: () -> Unit) {
    val activity = LocalActivity.current
    var refused by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(RequestPermission()) {
        // Android stops showing the question after two refusals; only its settings can change it then.
        refused = !it && activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
        onAnswer(it)
    }
    EmptyState(
        R.drawable.camera_camera,
        "Darkloom needs the camera to take photos and videos.",
        Modifier.fillMaxSize().safeDrawingPadding(),
    ) {
        Button(
            onClick = {
                if (refused && activity != null) {
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", activity.packageName, null),
                        ),
                    )
                } else {
                    request.launch(Manifest.permission.CAMERA)
                }
            },
        ) { Text(if (refused) "Open settings" else "Allow camera") }
        TextButton(onClick = onOpenGallery) { Text("Go to the gallery") }
    }
}

@Composable
private fun OpenCamera(
    model: CameraModel,
    onOpenGallery: () -> Unit,
    overLockScreen: Boolean,
    moreControls: List<ControlRow>,
    found: @Composable () -> Unit,
) {
    val activity = LocalActivity.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var showPanel by rememberSaveable { mutableStateOf(false) }
    var showGrid by rememberSaveable { mutableStateOf(false) }
    var timer by rememberSaveable { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var countdownJob by remember { mutableStateOf<Job?>(null) }
    // Going back once more leaves the app.
    var leaving by remember { mutableStateOf(false) }
    val recording = model.recordingState != RecordingState.IDLE

    var turn by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner, model.mode, model.style, model.facing, model.quality, model.raw, model.rawZoom, model.isReading, turn) { model.run(owner) }
    var tookHere by remember { mutableStateOf(false) }
    var tookPicture by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(model.lastSaved) {
        model.loadLastCapture()
        if (tookHere) tookPicture = model.lastCapture
    }
    LifecycleStartEffect(model) {
        // Whoever wakes the phone next may be someone else.
        onStopOrDispose {
            tookHere = false
            tookPicture = null
        }
    }
    LaunchedEffect(model.message) {
        if (model.message != null) {
            delay(4_000)
            model.message = null
        }
    }
    LifecycleResumeEffect(model) {
        // The last photo may have been deleted in another app.
        scope.launch { model.loadLastCapture() }
        // The camera over the lock screen may have taken the camera meanwhile.
        if (model.screen != null && model.screen !== owner) turn++
        // A countdown or an early press must not go off after the user has left the app.
        onPauseOrDispose {
            countdownJob?.cancel()
            countdown = 0
            leaving = false
            model.forgetPress()
        }
    }
    KeepUpright()
    FollowRotation(model)
    KeepScreenOn(recording)
    // Going back closes what is open first, and leaves only when repeated, so that a stray gesture cannot end a shoot.
    BackHandler(enabled = showPanel || countdown > 0 || model.takingPhoto || recording || !leaving) {
        when {
            showPanel -> showPanel = false
            countdown > 0 -> {
                countdownJob?.cancel()
                countdown = 0
            }
            // Leaving now would close the camera before the photo is saved.
            model.takingPhoto -> Unit
            !leaving -> leaving = true
            // Left to itself, Android may close the app, which would end the recording.
            recording -> activity?.moveTaskToBack(true)
        }
    }
    LaunchedEffect(leaving) {
        if (leaving) {
            delay(3_000)
            leaving = false
        }
    }

    // The notification is how the user stops a recording from the lock screen or another app. It records without either.
    val forVideo = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    val askForVideo = rememberLauncherForActivityResult(RequestMultiplePermissions()) { model.startRecording() }
    fun capture() {
        tookHere = true
        when {
            recording -> model.stopRecording()
            model.mode == CameraMode.PHOTO -> model.takePhoto()
            // Android cannot ask over the lock screen.
            overLockScreen || forVideo.all(model::isAllowed) -> model.startRecording()
            else -> askForVideo.launch(forVideo.toTypedArray())
        }
    }

    fun pressShutter() {
        val waiting = countdownJob?.isActive == true
        countdownJob?.cancel()
        countdown = 0
        if (waiting) return
        if (timer == 0 || recording) {
            capture()
        } else {
            countdownJob = scope.launch {
                for (left in timer downTo 1) {
                    countdown = left
                    delay(1_000)
                }
                countdown = 0
                capture()
            }
        }
    }
    val haptics = LocalHapticFeedback.current
    HardwareButtons(model.volumeKeys) { action, held ->
        when (action) {
            ButtonAction.SHUTTER -> if (!held && !model.takingPhoto && !model.shutterWaiting) {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                pressShutter()
            }
            ButtonAction.ZOOM_IN -> model.zoomStep(closer = true, held)
            ButtonAction.ZOOM_OUT -> model.zoomStep(closer = false, held)
        }
    }

    Box(Modifier.fillMaxSize().tapInstead(enabled = showPanel) { showPanel = false }) {
        if (model.screen === owner) PlacedViewfinder(model, showGrid)
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        // The video picture is narrower, and its buttons lie on it.
        val side = if (model.mode == CameraMode.PHOTO) 8.dp else 28.dp
        Box(Modifier.fillMaxWidth().height(TOP_BAR).padding(horizontal = side)) {
            FlashButton(model, Modifier.align(Alignment.CenterStart))
            if (recording) {
                RecordingTime(model, Modifier.align(Alignment.Center))
            } else if (model.mode == CameraMode.PHOTO) {
                PillSwitch(
                    PhotoStyle.entries.map { if (it == PhotoStyle.NATURAL) "Natural" else "Enhanced" },
                    selected = model.usedStyle.ordinal,
                    modifier = Modifier.align(Alignment.Center),
                    enabled = model.canPickStyle && countdown == 0 && !model.takingPhoto,
                    onSelect = { model.pickStyle(PhotoStyle.entries[it]) },
                )
            }
            RoundButton(
                R.drawable.camera_tune, "Camera controls", Modifier.align(Alignment.CenterEnd),
                colour = Shade, tint = if (showPanel) MaterialTheme.colorScheme.primary else Color.White,
            ) { showPanel = !showPanel }
        }
        (model.problem ?: when {
            model.canMove -> "Saving the photo"
            model.holdStill -> "Hold still"
            else -> model.message
        })?.let { Notice(it) }
        if (recording && model.screen !== owner) Notice("Still recording, without a picture here")
        if (leaving) Notice(if (recording) "Go back again to leave. Recording goes on." else "Go back again to leave")
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (countdown > 0) {
                // The dark circle keeps the number readable over a bright scene.
                Box(
                    Modifier.size(160.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text("$countdown", fontSize = 96.sp, color = Color.White) }
            }
        }
        AnimatedVisibility(
            showPanel,
            enter = fadeIn() + slideInVertically { it / 4 },
            exit = fadeOut() + slideOutVertically { it / 4 },
        ) {
            ControlPanel(
                model, timer, { timer = it }, showGrid, { showGrid = it }, enabled = !recording, moreControls,
            )
        }
        if (model.isReading && countdown == 0 && !model.takingPhoto) found()
        model.sceneMode?.let { scene ->
            SceneChip(scene, model.isAutomatic(scene), enabled = !model.takingPhoto) { model.setAutomatic(scene, it) }
        }
        ZoomButtons(model)
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording) {
                val paused = model.recordingState == RecordingState.PAUSED
                RoundButton(
                    if (paused) R.drawable.camera_resume else R.drawable.camera_pause,
                    if (paused) "Resume recording" else "Pause recording",
                    Modifier.size(SIDE_BUTTON), colour = Shade,
                    onClick = model::togglePause,
                )
            } else {
                GalleryButton(if (overLockScreen) tookPicture else model.lastCapture, enabled = !model.takingPhoto && countdown == 0, onOpenGallery)
            }
            Shutter(model, recording, onClick = { pressShutter() })
            if (model.features.canSwitch && !recording) {
                RoundButton(
                    R.drawable.camera_switch, "Switch camera", Modifier.size(SIDE_BUTTON),
                    enabled = countdown == 0, colour = Shade,
                ) {
                    model.switchLens()
                }
            } else {
                Box(Modifier.size(SIDE_BUTTON))
            }
        }
        // Keeps its place while recording, so that the shutter button does not move.
        Box(Modifier.padding(bottom = 8.dp).height(48.dp)) {
            if (!recording) {
                PillSwitch(
                    CameraMode.entries.map { if (it == CameraMode.PHOTO) "Photo" else "Video" },
                    selected = model.mode.ordinal,
                    enabled = countdown == 0 && !model.takingPhoto,
                    onSelect = { model.switchMode(CameraMode.entries[it]) },
                )
            }
        }
    }
}

/** While [enabled], a tap does this and nothing else, such as focusing. A pinch still gets through. */
private fun Modifier.tapInstead(enabled: Boolean, onTap: () -> Unit) = pointerInput(enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
        // The initial pass comes before the viewfinder's own gestures.
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        waitForUpOrCancellation(PointerEventPass.Initial)?.let {
            it.consume()
            onTap()
        }
    }
}

private val TOP_BAR = 64.dp
/** The shutter button and the Photo / Video switch. */
private val BOTTOM_CONTROLS = 164.dp
private val SIDE_BUTTON = 56.dp
private val CORNER = 24.dp

/** On a tall screen the picture is at the top, and the black space under it is left for the controls. */
@Composable
private fun PlacedViewfinder(model: CameraModel, showGrid: Boolean) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val photo = model.mode == CameraMode.PHOTO
        val place = when {
            maxHeight < maxWidth * (if (photo) 1.7f else 2f) -> Modifier.fillMaxSize()
            photo ->
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(top = TOP_BAR).aspectRatio(3 / 4f).roundCorners()
            // A little narrower than the screen, so that the picture ends above the shutter button.
            else ->
                Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
                    .padding(bottom = BOTTOM_CONTROLS).aspectRatio(9 / 16f, matchHeightConstraintsFirst = true).roundCorners()
        }
        Viewfinder(model, showGrid, place)
    }
}

/** Covers the corners instead of clipping, because Android draws the camera's picture in a layer of its own. */
private fun Modifier.roundCorners() = drawWithCache {
    val corners = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(size.toRect())
        addRoundRect(RoundRect(size.toRect(), CornerRadius(CORNER.toPx())))
    }
    onDrawWithContent {
        drawContent()
        drawPath(corners, Color.Black)
    }
}

@Composable
internal fun Viewfinder(model: CameraModel, showGrid: Boolean, modifier: Modifier = Modifier.fillMaxSize()) {
    var tap by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(tap) {
        if (tap != null) {
            delay(1_000)
            tap = null
        }
    }
    val blink = remember { Animatable(0f) }
    LaunchedEffect(model.takingPhoto) {
        if (model.takingPhoto) {
            blink.snapTo(0.7f)
            blink.animateTo(0f, tween(220))
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val request = model.surface ?: return@Box
        val live = model.live
        if (live == null) {
            CameraXViewfinder(
                surfaceRequest = request,
                modifier = Modifier.fillMaxSize().pinchToZoom(model),
                // The embedded kind keeps its surface while the app is hidden, so a recording goes on undisturbed. The other
                // kind may lose it, and setting up the camera for a new one could leave a gap.
                implementationMode = if (model.mode == CameraMode.VIDEO) ImplementationMode.EMBEDDED else ImplementationMode.EXTERNAL,
                alignment = Alignment.Center,
                contentScale = ContentScale.Fit,
                isTapToFocusEnabled = model.manual.focus == null,
                onTapToFocus = { offset, _ -> tap = offset },
                // The model smooths the zoom. CameraX would set it directly.
                isPinchToZoomEnabled = false,
            )
        } else {
            LiveViewfinder(model, live, onTapToFocus = { tap = it })
        }
        if (showGrid) Thirds(model.mode)
        tap?.let { FocusRing(it) }
        Canvas(Modifier.fillMaxSize()) { if (blink.value > 0) drawRect(Color.Black, alpha = blink.value) }
    }
}

@Composable
private fun BoxScope.FocusRing(at: Offset) {
    val accent = MaterialTheme.colorScheme.primary
    val scale = remember(at) { Animatable(1.5f) }
    LaunchedEffect(at) { scale.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)) }
    Box(
        Modifier.align(AbsoluteAlignment.TopLeft)
            .absoluteOffset { IntOffset(at.x.roundToInt() - 32.dp.roundToPx(), at.y.roundToInt() - 32.dp.roundToPx()) }
            .size(64.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .drawBehind {
                // The dark edges keep the bright ring visible on any colour.
                val radius = size.minDimension / 2 - 2.dp.toPx()
                drawCircle(Color.Black.copy(alpha = 0.5f), radius, style = Stroke(4.dp.toPx()))
                drawCircle(accent, radius, style = Stroke(2.dp.toPx()))
            },
    )
}

/** Rule-of-thirds lines over the picture itself, not over the black bars beside it. */
@Composable
private fun Thirds(mode: CameraMode) {
    Canvas(Modifier.fillMaxSize()) {
        val longOverShort = if (mode == CameraMode.PHOTO) 4f / 3f else 16f / 9f
        val wideOverHigh = if (size.width > size.height) longOverShort else 1 / longOverShort
        val width = minOf(size.width, size.height * wideOverHigh)
        val height = width / wideOverHigh
        val left = (size.width - width) / 2
        val top = (size.height - height) / 2
        for (i in 1..2) {
            val x = left + width * i / 3
            val y = top + height * i / 3
            // The dark edges keep the lines visible in front of white.
            for ((colour, thick) in listOf(Color.Black.copy(alpha = 0.3f) to 3.dp, Color.White.copy(alpha = 0.8f) to 1.dp)) {
                drawLine(colour, Offset(x, top), Offset(x, top + height), thick.toPx())
                drawLine(colour, Offset(left, y), Offset(left + width, y), thick.toPx())
            }
        }
    }
}

@Composable
private fun FlashButton(model: CameraModel, modifier: Modifier) {
    // Flash is part of automatic exposure, so it is off while exposure is manual.
    if (!model.features.hasFlash || (model.mode == CameraMode.PHOTO && model.manual.exposure != null)) return
    val (icon, name) = when {
        model.mode == CameraMode.VIDEO ->
            if (model.torch) R.drawable.camera_flash_on to "Turn light off" else R.drawable.camera_flash_off to "Turn light on"
        model.flash == ImageCapture.FLASH_MODE_ON -> R.drawable.camera_flash_on to "Flash on"
        model.flash == ImageCapture.FLASH_MODE_OFF -> R.drawable.camera_flash_off to "Flash off"
        else -> R.drawable.camera_flash_auto to "Flash automatic"
    }
    val lit = icon == R.drawable.camera_flash_on
    RoundButton(
        icon, name, modifier, colour = Shade, tint = if (lit) MaterialTheme.colorScheme.primary else Color.White,
        onClick = if (model.mode == CameraMode.VIDEO) model::toggleTorch else model::nextFlash,
    )
}

@Composable
private fun RecordingTime(model: CameraModel, modifier: Modifier) {
    val silent = !model.isAllowed(Manifest.permission.RECORD_AUDIO)
    val paused = model.recordingState == RecordingState.PAUSED
    Text(
        durationLabel(model.recordedNs) + (if (paused) " paused" else "") + (if (silent) ", no sound" else ""),
        modifier.background(if (paused) Shade else RecordRed, CircleShape).padding(horizontal = 16.dp, vertical = 8.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
    )
}

/** Appears when the camera sees a close-up or a dark scene. Tapping it turns that automatic mode off or on. */
@Composable
private fun SceneChip(scene: SceneMode, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Choice(scene.label + if (on) "" else " off", on, enabled) { onChange(!on) }
}

internal val SceneMode.label get() = if (this == SceneMode.NIGHT) "Night" else "Macro"

@Composable
private fun ZoomButtons(model: CameraModel) {
    val steps = model.zoomSteps.ifEmpty { return }
    val zoom = model.shownZoom
    // A camera with one lens has nothing to choose, but a pinch should still show how far it went.
    if (steps.size == 1 && abs(zoom - steps.first()) < 0.05f) return
    val active = steps.lastOrNull { it <= zoom + 0.01f } ?: steps.first()
    val haptics = LocalHapticFeedback.current
    Row(Modifier.padding(4.dp).background(Shade, CircleShape)) {
        for (step in steps) {
            val isActive = step == active
            Box(
                Modifier.clip(CircleShape)
                    .selectable(isActive, role = Role.RadioButton) {
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        model.zoomTo(step)
                    }
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).padding(5.dp)
                    .background(if (isActive) Color.Black.copy(alpha = 0.6f) else Color.Transparent, CircleShape)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    zoomLabel(if (isActive) zoom else step),
                    color = if (isActive) MaterialTheme.colorScheme.primary else Color.White,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun GalleryButton(picture: Bitmap?, enabled: Boolean, onClick: () -> Unit) {
    if (picture == null) {
        RoundButton(R.drawable.camera_gallery, "Open gallery", Modifier.size(SIDE_BUTTON), enabled, Shade, onClick = onClick)
    } else {
        Image(
            remember(picture) { picture.asImageBitmap() },
            "Open gallery",
            Modifier.size(SIDE_BUTTON).clip(RoundedCornerShape(16.dp))
                .border(2.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(16.dp))
                .clickable(enabled, role = Role.Button, onClick = onClick),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun Shutter(model: CameraModel, recording: Boolean, onClick: () -> Unit) {
    val label = when {
        recording -> "Stop recording"
        model.mode == CameraMode.VIDEO -> "Start recording"
        else -> "Take photo"
    }
    val haptics = LocalHapticFeedback.current
    val interactions = remember { MutableInteractionSource() }
    val colour by animateColorAsState(
        when {
            model.takingPhoto || model.shutterWaiting -> Color.Gray
            model.mode == CameraMode.VIDEO -> RecordRed
            else -> Color.White
        },
        label = "shutter",
    )
    // The round button becomes a small square while recording.
    val size by animateDpAsState(if (recording) 32.dp else 66.dp, label = "size")
    val corner by animateDpAsState(if (recording) 8.dp else 33.dp, label = "corner")
    Box(
        Modifier.size(84.dp)
            .border(4.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(
                interactions, null, enabled = !model.takingPhoto && !model.shutterWaiting, role = Role.Button,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    onClick()
                },
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.pressable(interactions).size(size).background(colour, RoundedCornerShape(corner))) }
}

@Composable
private fun Notice(text: String) {
    Text(
        text,
        Modifier.padding(8.dp).background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        color = Color.White,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** A turning screen would interrupt framing. Android ignores this on tablets, which is fine. */
@SuppressLint("SourceLockedOrientationActivity")
@Composable
private fun KeepUpright() {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity) {
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { activity.requestedOrientation = before }
    }
}

@Composable
internal fun FollowRotation(model: CameraModel) {
    val context = LocalContext.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration, model.surface) { model.rotateDisplay(view.display?.rotation ?: Surface.ROTATION_0) }
    DisposableEffect(model) {
        val listener = object : OrientationEventListener(context) {
            private var last = -1

            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                // The sensor turns the opposite way to Surface.ROTATION_*.
                val rotation = when (degrees) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                // Holding the phone near a diagonal should not flip the photo back and forth.
                val centre = when (rotation) {
                    Surface.ROTATION_270 -> 90
                    Surface.ROTATION_180 -> 180
                    Surface.ROTATION_90 -> 270
                    else -> if (degrees > 180) 360 else 0
                }
                if (rotation != last && (last == -1 || abs(degrees - centre) < 35)) {
                    last = rotation
                    model.rotate(rotation)
                }
            }
        }
        listener.enable()
        onDispose { listener.disable() }
    }
}

@Composable
private fun KeepScreenOn(on: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window, on) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}
