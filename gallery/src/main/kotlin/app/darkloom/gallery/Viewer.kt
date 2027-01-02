package app.darkloom.gallery

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.darkloom.design.RoundButton
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.awaitCancellation

/** Shows one photo or video at a time, full screen, with the rest of [items] a swipe away. */
@Composable
internal fun Viewer(
    model: GalleryViewModel,
    place: Place,
    items: List<MediaItem>,
    library: Library?,
    startId: Long,
    onEdit: (MediaItem) -> Unit,
    onCutOut: (MediaItem) -> Unit,
    onClose: () -> Unit,
) {
    // The last photo may have just been trashed, here or in another app.
    if (items.isEmpty()) {
        LaunchedEffect(library) { if (library != null) onClose() }
        return
    }
    val pager = rememberPagerState(
        initialPage = remember { items.indexOfFirst { it.id == startId }.coerceAtLeast(0) },
    ) { items.size }
    var showBars by remember { mutableStateOf(true) }
    val current = items.getOrNull(pager.currentPage)
    var moving by remember { mutableStateOf<Long?>(null) }
    BackHandler(onBack = onClose)
    ShowHdr()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { items[it].id }, beyondViewportPageCount = 1) { page ->
            val item = items[page]
            val active = pager.settledPage == page
            if (item.isVideo) {
                VideoPage(item, model.pictures, active)
            } else {
                PhotoPage(item, model.pictures, active, onMoving = { moving = item.id }) { showBars = !showBars }
            }
        }
        AnimatedVisibility(showBars || current?.isVideo == true, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(SHADE, Color.Transparent)))
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundButton(R.drawable.gallery_back, "Back", onClick = onClose)
                    if (current != null) {
                        val taken = Instant.ofEpochMilli(current.takenMs).atZone(ZoneId.systemDefault())
                        Column(Modifier.padding(start = 8.dp)) {
                            Text(DAY.format(taken), color = Color.White, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${TIME.format(taken)} · ${current.folderName}", color = Color.White.copy(alpha = 0.8f),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, SHADE)))
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    // Editing would keep only the first picture of an animation.
                    val edit = onEdit.takeIf { current?.id != moving }
                    ItemActions(model, place, listOfNotNull(current), library, edit, onCutOut, onDone = {})
                }
            }
        }
    }
}

/** Dark enough for white words over a bright sky. */
private val SHADE = Color.Black.copy(alpha = 0.75f)
private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

/** Lets Ultra HDR photos and HDR videos use the screen's extra brightness. */
@Composable
private fun ShowHdr() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        window.colorMode = ActivityInfo.COLOR_MODE_HDR
        onDispose { window.colorMode = ActivityInfo.COLOR_MODE_DEFAULT }
    }
}

@Composable
private fun PhotoPage(item: MediaItem, pictures: ImageLoader, active: Boolean, onMoving: () -> Unit, onTap: () -> Unit) {
    val context = LocalContext.current
    val zoom = remember(item.id) { Zoom() }
    val motion = remember(item.id) { Motion() }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(motion, item.modifiedS, active) {
        if (!active) return@LaunchedEffect
        try {
            withPicture({ openMovingPicture(context.contentResolver, item, LONGEST_MOVING) }) { picture ->
                motion.show(picture)
                onMoving()
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    motion.play()
                    try {
                        awaitCancellation()
                    } finally {
                        motion.pause()
                    }
                }
            }
        } finally {
            motion.show(null)
        }
    }
    LaunchedEffect(active) { if (!active) zoom.reset() }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(zoom) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        // One finger on an unzoomed photo is left alone, so it swipes to the next one.
                        if (zoom.isZoomed || event.changes.count { it.pressed } > 1) {
                            val centre = event.calculateCentroid()
                            if (centre != Offset.Unspecified) {
                                zoom.change(centre, event.calculatePan(), event.calculateZoom(), size.toSize())
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(zoom) {
                detectTapGestures(onDoubleTap = { zoom.toggle(it, size.toSize()) }, onTap = { onTap() })
            }
            .graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.offset.x
                translationY = zoom.offset.y
            },
    ) {
        val thumbnailKey = "thumbnail:${item.uri}:${item.modifiedS}"
        AsyncImage(
            model = remember(item.uri, item.modifiedS) {
                ImageRequest.Builder(context)
                    .data(item.picture)
                    .memoryCacheKeyExtra("modified", "${item.modifiedS}")
                    .placeholderMemoryCacheKey(thumbnailKey)
                    .build()
            },
            contentDescription = describe(item),
            imageLoader = pictures,
            modifier = Modifier.fillMaxSize().then(remember(motion) { motion.modifier(crop = false) }),
            contentScale = ContentScale.Fit,
        )
        // The picture above is only as sharp as the screen, so zooming in loads a larger one over it.
        if (active && zoom.scale > 1.5f && motion.picture == null) {
            AsyncImage(
                model = remember(item.uri, item.modifiedS) {
                    ImageRequest.Builder(context)
                        .data(item.picture)
                        .size(ZOOMED_PIXELS)
                        // Keeping a picture this large would push the grid's thumbnails out of memory.
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .build()
                },
                contentDescription = null,
                imageLoader = pictures,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        }
    }
}

/** Android refuses to draw a bitmap over 100 MB, and a square this size is 64 MB. */
private const val ZOOMED_PIXELS = 4096

private const val LONGEST_MOVING = 2048

@OptIn(UnstableApi::class)
@Composable
private fun VideoPage(item: MediaItem, pictures: ImageLoader, active: Boolean) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 56.dp, bottom = 72.dp)) {
        if (!active) {
            AsyncImage(item.thumbnail, describe(item), pictures, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            return@Box
        }
        val context = LocalContext.current
        val player = remember(item.id) {
            ExoPlayer.Builder(context)
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .apply {
                    setMediaItem(androidx.media3.common.MediaItem.fromUri(item.uri))
                    prepare()
                    play()
                }
        }
        DisposableEffect(player) { onDispose { player.release() } }
        LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setErrorMessageProvider { android.util.Pair(0, "This video cannot be played on this phone") }
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
