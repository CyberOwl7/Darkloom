package app.darkloom.gallery

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest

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
    BackHandler(onBack = onClose)
    ShowHdr()

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { items[it].id }, beyondViewportPageCount = 1) { page ->
            val item = items[page]
            val active = pager.settledPage == page
            if (item.isVideo) {
                VideoPage(item, model.pictures, active)
            } else {
                PhotoPage(item, model.pictures, active) { showBars = !showBars }
            }
        }
        if (showBars || current?.isVideo == true) {
            Row(
                Modifier.fillMaxWidth().background(BAR).statusBarsPadding().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarButton(R.drawable.gallery_back, "Back", onClick = onClose)
                if (current != null) Text(describe(current), color = Color.White)
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(BAR).navigationBarsPadding().padding(4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                ItemActions(model, place, listOfNotNull(current), library, onEdit, onCutOut, onDone = {})
            }
        }
    }
}

private val BAR = Color.Black.copy(alpha = 0.5f)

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
private fun PhotoPage(item: MediaItem, pictures: ImageLoader, active: Boolean, onTap: () -> Unit) {
    val context = LocalContext.current
    val zoom = remember(item.id) { Zoom() }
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
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
        // The picture above is only as sharp as the screen, so zooming in loads a larger one over it.
        if (active && zoom.scale > 1.5f) {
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

@OptIn(UnstableApi::class)
@Composable
private fun VideoPage(item: MediaItem, pictures: ImageLoader, active: Boolean) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(vertical = 56.dp)) {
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
