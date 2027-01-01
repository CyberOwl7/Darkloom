package app.darkloom.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val SHADE = Color.Black.copy(alpha = 0.45f)

@Composable
fun CameraScreen(model: CameraModel, onOpenGallery: () -> Unit) {
    var allowed by remember { mutableStateOf(model.isAllowed(Manifest.permission.CAMERA)) }
    // Covers permission being turned on in Android's settings.
    LifecycleResumeEffect(model) {
        allowed = model.isAllowed(Manifest.permission.CAMERA)
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (allowed) {
            OpenCamera(model, onOpenGallery)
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
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Darkloom needs the camera to take photos and videos.", textAlign = TextAlign.Center, color = Color.White)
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
private fun OpenCamera(model: CameraModel, onOpenGallery: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var showPanel by rememberSaveable { mutableStateOf(false) }
    var showGrid by rememberSaveable { mutableStateOf(false) }
    var timer by rememberSaveable { mutableIntStateOf(0) }
    var countdown by remember { mutableIntStateOf(0) }
    var countdownJob by remember { mutableStateOf<Job?>(null) }
    val recording = model.recordingState != RecordingState.IDLE

    LaunchedEffect(owner, model.mode, model.style, model.facing, model.quality, model.raw, model.rawZoom) { model.run(owner) }
    LaunchedEffect(model.lastSaved) { model.loadLastCapture() }
    LaunchedEffect(model.message) {
        if (model.message != null) {
            delay(4_000)
            model.message = null
        }
    }
    // A countdown or an early press must not go off after the user has left the app.
    LifecycleResumeEffect(model) {
        onPauseOrDispose {
            countdownJob?.cancel()
            countdown = 0
            model.forgetPress()
        }
    }
    KeepUpright()
    FollowRotation(model)
    KeepScreenOn(recording)
    // Leaving now would close the camera before the photo is saved.
    BackHandler(enabled = model.takingPhoto) { }

    // The notification is how the user stops a recording from the lock screen or another app. It records without either.
    val forVideo = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    val askForVideo = rememberLauncherForActivityResult(RequestMultiplePermissions()) { model.startRecording() }
    fun capture() = when {
        recording -> model.stopRecording()
        model.mode == CameraMode.PHOTO -> model.takePhoto()
        forVideo.all(model::isAllowed) -> model.startRecording()
        else -> askForVideo.launch(forVideo.toTypedArray())
    }

    Viewfinder(model, showGrid)

    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlashButton(model)
            if (recording) RecordingTime(model)
            RoundButton(R.drawable.camera_tune, "Camera controls") { showPanel = !showPanel }
        }
        (model.problem ?: when {
            model.canMove -> "Saving the photo"
            model.holdStill -> "Hold still"
            else -> model.message
        })?.let { Notice(it) }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (countdown > 0) {
                // The dark circle keeps the number readable over a bright scene.
                Box(
                    Modifier.size(160.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Text("$countdown", fontSize = 96.sp, color = Color.White) }
            }
        }
        if (showPanel) {
            ControlPanel(
                model, timer, { timer = it }, showGrid, { showGrid = it }, enabled = !recording,
            )
        }
        model.sceneMode?.let { scene ->
            SceneChip(scene, model.isAutomatic(scene), enabled = !model.takingPhoto) { model.setAutomatic(scene, it) }
        }
        ZoomButtons(model)
        if (model.mode == CameraMode.PHOTO) {
            Row(
                Modifier.background(SHADE, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (style in PhotoStyle.entries) {
                    FilterChip(
                        selected = model.usedStyle == style,
                        enabled = model.canPickStyle && countdown == 0 && !model.takingPhoto,
                        onClick = { model.pickStyle(style) },
                        label = { Text(if (style == PhotoStyle.NATURAL) "Natural" else "Enhanced") },
                    )
                }
            }
        }
        if (!recording) {
            Row(
                Modifier.background(SHADE, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (mode in CameraMode.entries) {
                    FilterChip(
                        selected = model.mode == mode,
                        enabled = countdown == 0 && !model.takingPhoto,
                        onClick = { model.switchMode(mode) },
                        label = { Text(if (mode == CameraMode.PHOTO) "Photo" else "Video") },
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recording) {
                val paused = model.recordingState == RecordingState.PAUSED
                RoundButton(
                    if (paused) R.drawable.camera_resume else R.drawable.camera_pause,
                    if (paused) "Resume recording" else "Pause recording",
                    onClick = model::togglePause,
                )
            } else {
                GalleryButton(model, enabled = !model.takingPhoto && countdown == 0, onOpenGallery)
            }
            Shutter(model, recording) {
                val waiting = countdownJob?.isActive == true
                countdownJob?.cancel()
                countdown = 0
                if (!waiting) {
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
            }
            if (model.features.canSwitch && !recording) {
                RoundButton(R.drawable.camera_switch, "Switch camera", enabled = countdown == 0) {
                    model.switchLens()
                }
            } else {
                Box(Modifier.size(56.dp))
            }
        }
    }
}

@Composable
internal fun Viewfinder(model: CameraModel, showGrid: Boolean) {
    var tap by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(tap) {
        if (tap != null) {
            delay(1_000)
            tap = null
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val request = model.surface ?: return@Box
        val live = model.live
        if (live == null) {
            CameraXViewfinder(
                surfaceRequest = request,
                modifier = Modifier.fillMaxSize().pinchToZoom(model),
                // The embedded kind keeps its surface while the app is hidden. The other kind loses it, and getting a new
                // one restarts the camera, which would leave a gap in the recording.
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
        tap?.let {
            Box(
                Modifier.align(Alignment.TopStart)
                    .offset { IntOffset(it.x.roundToInt() - 32.dp.roundToPx(), it.y.roundToInt() - 32.dp.roundToPx()) }
                    .size(64.dp)
                    .border(1.5.dp, Color.White, CircleShape),
            )
        }
    }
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
            drawLine(Color.White.copy(alpha = 0.5f), Offset(x, top), Offset(x, top + height), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.5f), Offset(left, y), Offset(left + width, y), 1.dp.toPx())
        }
    }
}

@Composable
private fun FlashButton(model: CameraModel) {
    when {
        !model.features.hasFlash -> Box(Modifier.size(56.dp))
        model.mode == CameraMode.VIDEO -> RoundButton(
            if (model.torch) R.drawable.camera_flash_on else R.drawable.camera_flash_off,
            if (model.torch) "Turn light off" else "Turn light on",
            onClick = model::toggleTorch,
        )
        // Flash is part of automatic exposure, so it is off while exposure is manual.
        model.manual.exposure != null -> Box(Modifier.size(56.dp))
        else -> {
            val (icon, name) = when (model.flash) {
                ImageCapture.FLASH_MODE_ON -> R.drawable.camera_flash_on to "Flash on"
                ImageCapture.FLASH_MODE_OFF -> R.drawable.camera_flash_off to "Flash off"
                else -> R.drawable.camera_flash_auto to "Flash automatic"
            }
            RoundButton(icon, name, onClick = model::nextFlash)
        }
    }
}

@Composable
private fun RecordingTime(model: CameraModel) {
    val silent = !model.isAllowed(Manifest.permission.RECORD_AUDIO)
    val paused = model.recordingState == RecordingState.PAUSED
    Text(
        durationLabel(model.recordedNs) + (if (paused) " paused" else "") + (if (silent) ", no sound" else ""),
        Modifier.background(if (paused) SHADE else Color(0xFFB3261E), RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp),
        color = Color.White,
    )
}

/** Appears when the camera sees a close-up or a dark scene. Tapping it turns that automatic mode off or on. */
@Composable
private fun SceneChip(scene: SceneMode, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Box(Modifier.background(SHADE, RoundedCornerShape(12.dp)).padding(horizontal = 8.dp)) {
        FilterChip(on, { onChange(!on) }, { Text(scene.label + if (on) "" else " off") }, enabled = enabled)
    }
}

internal val SceneMode.label get() = if (this == SceneMode.NIGHT) "Night" else "Macro"

@Composable
private fun ZoomButtons(model: CameraModel) {
    val steps = model.zoomSteps.ifEmpty { return }
    val zoom = model.shownZoom
    val active = steps.lastOrNull { it <= zoom + 0.01f } ?: steps.first()
    Row(
        Modifier.padding(4.dp).background(SHADE, CircleShape),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (step in steps) {
            TextButton(onClick = { model.zoomTo(step) }) {
                Text(
                    zoomLabel(if (step == active) zoom else step),
                    color = if (step == active) MaterialTheme.colorScheme.primary else Color.White,
                )
            }
        }
    }
}

@Composable
private fun GalleryButton(model: CameraModel, enabled: Boolean, onClick: () -> Unit) {
    val picture = model.lastCapture
    if (picture == null) {
        RoundButton(R.drawable.camera_gallery, "Open gallery", enabled, onClick)
    } else {
        Image(
            remember(picture) { picture.asImageBitmap() },
            "Open gallery",
            Modifier.size(56.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick),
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
    Box(
        Modifier.size(80.dp)
            .border(4.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(enabled = !model.takingPhoto && !model.shutterWaiting, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val colour = when {
            model.takingPhoto || model.shutterWaiting -> Color.Gray
            model.mode == CameraMode.VIDEO -> Color(0xFFE53935)
            else -> Color.White
        }
        Box(
            Modifier.size(if (recording) 32.dp else 62.dp)
                .background(colour, if (recording) RoundedCornerShape(6.dp) else CircleShape),
        )
    }
}

@Composable
internal fun RoundButton(icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(56.dp).padding(4.dp).background(SHADE, CircleShape), enabled) {
        Icon(painterResource(icon), label, tint = if (enabled) Color.White else Color.Gray)
    }
}

@Composable
private fun Notice(text: String) {
    Text(
        text,
        Modifier.padding(8.dp).background(SHADE, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        color = Color.White,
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
