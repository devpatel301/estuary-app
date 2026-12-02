package chat.estuary.ui.media

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.TimelineEvent
import chat.estuary.ui.common.formatDateDivider
import chat.estuary.ui.common.formatTime
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A picture (zoomable) or video, full screen on black, with share and save. Opened from a
 * message ([from]) of [chat], it pages through the chat's other photos and videos too, as in
 * WhatsApp: older ones to the left, newer ones to the right. Ones the chat's gallery doesn't list
 * (stickers, messages still being sent) are shown on their own.
 */
@Composable
fun MediaViewer(item: ViewerItem, onDismiss: () -> Unit, chat: ChatRef? = null, from: TimelineEvent? = null) {
    val start = remember(item, from) { viewerPageOf(item, from) }
    MediaPagerViewer(start, chat?.takeIf { inGallery(from) }, onDismiss)
}

/**
 * The viewer, starting at [start]. With [chat] it finds [start] among the chat's photos and videos
 * and pages through them from there, loading older ones as they come near; until then (or if it
 * isn't among them) it shows [start] alone.
 */
@Composable
internal fun MediaPagerViewer(start: ViewerPage, chat: ChatRef?, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val media = remember(start, chat) { chat?.let { ChatMedia(app, it) } }
    var found by remember(media) { mutableStateOf(false) }
    // Newest first; the pager lays them out from the right.
    val pages by remember(media) { derivedStateOf { if (found && media != null) media.pages else listOf(start) } }
    val pager = rememberPagerState { pages.size }
    LaunchedEffect(media) {
        val index = media?.find(start) ?: return@LaunchedEffect
        found = true
        // Applied with the new pages, so the opened one stays on screen.
        pager.requestScrollToPage(index)
    }
    // Older ones load as the oldest loaded one comes near.
    LaunchedEffect(media, found) {
        if (media == null || !found) return@LaunchedEffect
        snapshotFlow { pager.currentPage }.collect { page ->
            var loads = 0
            while (!media.done && page >= media.pages.size - PRELOAD_PAGES && loads++ < MAX_LOADS_IN_A_ROW) {
                media.loadOlder()
            }
        }
    }
    // The page the pager has settled on: only it plays its video and keeps its zoom.
    var activeKey by remember(media) { mutableStateOf(start.key) }
    LaunchedEffect(pager, media) {
        snapshotFlow { pages.getOrNull(pager.settledPage)?.key }.collect { key -> if (key != null) activeKey = key }
    }
    // Downloaded files of the composed pages, for share and save.
    val files = remember(media) { mutableStateMapOf<String, File>() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                state = pager,
                // Page 0 (the newest) on the right: older ones are to the left.
                reverseLayout = true,
                // The neighbouring pages are composed too, so their pictures are ready when swiped to.
                beyondViewportPageCount = 1,
                pageSpacing = 16.dp,
                key = { pages.getOrNull(it)?.key ?: it },
                modifier = Modifier.fillMaxSize(),
            ) { index ->
                pages.getOrNull(index)?.let { page ->
                    ViewerPageContent(page, active = page.key == activeKey, files)
                }
            }
            val current = pages.getOrNull(pager.currentPage) ?: start
            ViewerTopBar(current, files[current.key], onDismiss)
        }
    }
}

/**
 * One photo or video of the viewer. Photos load on the neighbouring pages too; a video loads and
 * plays only on the [active] page (the others show its thumbnail).
 */
@Composable
private fun ViewerPageContent(page: ViewerPage, active: Boolean, files: MutableMap<String, File>) {
    val item = page.item
    val media = item.media
    val video = item is ViewerItem.Video
    val handle = rememberMedia(item.accountId, media.source, auto = active || !video)
    val preview = rememberMedia(item.accountId, media.thumbnail)
    val file = handle?.file
    DisposableEffect(page.key, file) {
        if (file != null) files[page.key] = file
        onDispose { files.remove(page.key) }
    }
    Box(Modifier.fillMaxSize()) {
        when {
            file != null && !video -> ZoomableImage(file, active, inPager = true)
            file != null && active -> VideoPlayer(file, loop = media.isGif)
            else -> {
                preview?.file?.let {
                    AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                val state = handle?.state
                when {
                    video && !active -> Icon(
                        Icons.Default.PlayArrow,
                        stringResource(R.string.media_play),
                        tint = Color.White,
                        modifier = Modifier.align(Alignment.Center).size(64.dp),
                    )
                    state is MediaLoad.Failed -> Text(state.message, color = Color.White, modifier = Modifier.align(Alignment.Center))
                    else -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                }
            }
        }
    }
}

/** Close, who sent the shown photo or video and when, and share and save once it's downloaded. */
@Composable
private fun ViewerTopBar(page: ViewerPage, file: File?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val media = page.item.media
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.4f))
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        IconButton(onClick = onDismiss) {
            Icon(Icons.Default.Close, stringResource(R.string.action_close), tint = Color.White)
        }
        Column(Modifier.weight(1f)) {
            val sender = if (page.isOwn) stringResource(R.string.timeline_you) else page.senderName
            val sent = page.timestampMs?.let { stringResource(R.string.viewer_sent_at, formatDateDivider(it), formatTime(it)) }
            if (sender == null && sent == null) {
                Text(media.filename.orEmpty(), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (sender != null) {
                Text(
                    sender,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (sent != null) {
                Text(
                    sent,
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (file != null) {
            IconButton(onClick = { context.shareFile(file, media.mimetype) }) {
                Icon(Icons.Default.Share, stringResource(R.string.media_share), tint = Color.White)
            }
            IconButton(onClick = {
                scope.launch {
                    val saved = runCatching { context.saveToDevice(file, media.mimetype, media.filename) }.getOrDefault(false)
                    Toast.makeText(
                        context,
                        if (saved) R.string.media_saved else R.string.media_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }) {
                Icon(painterResource(R.drawable.ic_download), stringResource(R.string.media_save), tint = Color.White)
            }
        }
    }
}

/**
 * A profile picture full screen on black, zoomable: the small one at once, then the full-size
 * one when it has loaded.
 */
@Composable
fun AvatarViewer(accountId: String, avatarUrl: String, name: String, small: File?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    var loading by remember { mutableStateOf(true) }
    val full by produceState<File?>(null, accountId, avatarUrl) {
        value = try {
            app.core.get().loadFullAvatar(accountId, avatarUrl)?.let(::File)
        } catch (_: CoreException) {
            null
        }
        loading = false
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val file = full ?: small
            if (file != null) ZoomableImage(file)
            if (loading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.4f))
                    .windowInsetsPadding(WindowInsets.safeDrawing),
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, stringResource(R.string.action_close), tint = Color.White)
                }
                Text(name, color = Color.White, maxLines = 1, modifier = Modifier.weight(1f))
                if (file != null) {
                    IconButton(onClick = { context.shareFile(file, "image/jpeg") }) {
                        Icon(Icons.Default.Share, stringResource(R.string.media_share), tint = Color.White)
                    }
                }
            }
        }
    }
}

/**
 * Pinch to zoom, drag to pan, double-tap to zoom in (where tapped) or back out. [inPager]: a
 * sideways drag turns the page instead unless the picture is zoomed in and can still move that
 * way; and when the page isn't [active] any more the picture is shown whole again.
 */
@Composable
private fun ZoomableImage(file: File, active: Boolean = true, inPager: Boolean = false) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(Size.Zero) }
    var picture by remember { mutableStateOf(Size.Unspecified) }
    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }

    // How far the picture (fitted in the box, then zoomed by [s]) reaches past each edge.
    fun reach(s: Float): Offset {
        val fits = picture.isSpecified && picture.width > 0f && picture.height > 0f && box.width > 0f && box.height > 0f
        val fit = if (fits) min(box.width / picture.width, box.height / picture.height) else 1f
        val width = if (fits) picture.width * fit else box.width
        val height = if (fits) picture.height * fit else box.height
        return Offset(max(0f, (width * s - box.width) / 2f), max(0f, (height * s - box.height) / 2f))
    }

    fun clamp(o: Offset, s: Float): Offset {
        val r = reach(s)
        return Offset(o.x.coerceIn(-r.x, r.x), o.y.coerceIn(-r.y, r.y))
    }

    // Zooms by [zoom] about [centroid] (keeping that point under the fingers), then moves by [pan].
    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
        if (newScale == 1f) {
            scale = 1f
            offset = Offset.Zero
            return
        }
        val anchor = if (centroid.isSpecified) centroid - Offset(box.width / 2f, box.height / 2f) else Offset.Zero
        offset = clamp(anchor - (anchor - offset) * (newScale / scale) + pan, newScale)
        scale = newScale
    }

    // Whether the zoomed picture can still move sideways in the direction of [pan].
    fun canMoveSideways(pan: Offset): Boolean {
        val r = reach(scale).x
        return when {
            pan.x > 0f -> offset.x < r - EDGE_SLACK
            pan.x < 0f -> offset.x > -r + EDGE_SLACK
            else -> false
        }
    }

    AsyncImage(
        model = file,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        onSuccess = { picture = it.painter.intrinsicSize },
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { box = it.toSize() }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { tap ->
                    if (scale > 1f) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        transform(tap, Offset.Zero, DOUBLE_TAP_ZOOM)
                    }
                })
            }
            .pointerInput(inPager) {
                detectZoomAndPan(
                    takesDrag = { pan -> scale > 1f && (!inPager || abs(pan.y) > abs(pan.x) || canMoveSideways(pan)) },
                    onGesture = { centroid, pan, zoom -> transform(centroid, pan, zoom) },
                )
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    )
}

/**
 * Pinches and drags of a zoomable picture. A pinch is always the picture's; a one-finger drag is
 * only if [takesDrag] for its direction once it passes the touch slop. Drags it doesn't take are
 * left unconsumed, for a pager around it to turn the page.
 */
private suspend fun PointerInputScope.detectZoomAndPan(
    takesDrag: (pan: Offset) -> Boolean,
    onGesture: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        var mine = false
        var pan = Offset.Zero
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.none { it.pressed }) break
            if (!mine) {
                // Someone else (the pager) took it.
                if (event.changes.any { it.isConsumed }) break
                pan += event.calculatePan()
                when {
                    event.changes.count { it.pressed } > 1 -> mine = true
                    pan.getDistance() > slop -> if (takesDrag(pan)) mine = true else break
                    else -> continue
                }
            }
            val zoom = event.calculateZoom()
            val move = event.calculatePan()
            if (zoom != 1f || move != Offset.Zero) onGesture(event.calculateCentroid(useCurrent = false), move, zoom)
            // All of it, so the pager can't pick the gesture up halfway.
            event.changes.forEach { it.consume() }
        }
    }
}

/** Plays a downloaded video with the standard controls. */
@Composable
private fun VideoPlayer(file: File, loop: Boolean = false) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(file) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true
        // GIFs play over and over, as GIFs do.
        if (loop) player.repeatMode = Player.REPEAT_MODE_ONE
        onDispose { player.release() }
    }
    AndroidView(
        factory = { PlayerView(it).apply { this.player = player } },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Older photos and videos start loading this many pages before the oldest loaded one. */
private const val PRELOAD_PAGES = 5

/** Gallery pages loaded one after another while still near the oldest (some have none to show). */
private const val MAX_LOADS_IN_A_ROW = 3

private const val MAX_ZOOM = 6f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** Pixels short of an edge that count as at it. */
private const val EDGE_SLACK = 0.5f
