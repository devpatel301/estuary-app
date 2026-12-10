package chat.estuary.ui.media

import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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

/**
 * A picture (zoomable) or video, full screen on black, with share and save. Opened from a
 * message ([from]) of [chat], it pages through the chat's other photos and videos too, as in
 * WhatsApp: older ones to the left, newer ones to the right. Ones the chat's gallery doesn't list
 * (stickers, messages still being sent) are shown on their own. With [actions] (a chat's timeline
 * behind it) the message on screen can be replied to, reacted to and forwarded from here.
 *
 * A tap on the picture or video hides the bars (and the system's) so it has the whole screen, and
 * brings them back; dragging the picture up or down closes it.
 */
@Composable
fun MediaViewer(
    item: ViewerItem,
    onDismiss: () -> Unit,
    chat: ChatRef? = null,
    from: TimelineEvent? = null,
    actions: ViewerActions? = null,
) {
    val start = remember(item, from) { viewerPageOf(item, from) }
    MediaPagerViewer(start, chat?.takeIf { inGallery(from) }, onDismiss, actions)
}

/**
 * The viewer, starting at [start]. With [chat] it finds [start] among the chat's photos and videos
 * and pages through them from there, loading older ones as they come near; until then (or if it
 * isn't among them) it shows [start] alone.
 */
@Composable
internal fun MediaPagerViewer(start: ViewerPage, chat: ChatRef?, onDismiss: () -> Unit, actions: ViewerActions? = null) {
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
    // The bars (the viewer's and the system's): a tap on the picture or video hides or shows them.
    var chrome by remember { mutableStateOf(true) }
    // How far a picture is dragged away to close (0 to 1): the black and the bars fade with it.
    // Read only when drawing, so dragging doesn't recompose the viewer.
    val dismissing = remember { mutableFloatStateOf(0f) }
    // The bottom bar's height, kept clear under a video for the player's own controls.
    var bottomBarHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ViewerSystemBars(shown = chrome)
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 1f - dismissing.floatValue) }) {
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
                    val withBar = actions?.eventOf(page.key) != null
                    ViewerPageContent(
                        page,
                        active = page.key == activeKey,
                        files = files,
                        onTap = { chrome = !chrome },
                        // A video's controls and the viewer's bars come and go together.
                        onControls = { shown -> if (page.key == activeKey) chrome = shown },
                        onDismiss = onDismiss,
                        onDismissProgress = { dismissing.floatValue = it },
                        bottomInset = if (withBar) with(density) { bottomBarHeight.toDp() } else 0.dp,
                    )
                }
            }
            val current = pages.getOrNull(pager.currentPage) ?: start
            val fade = Modifier.graphicsLayer { alpha = 1f - dismissing.floatValue }
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter).then(fade),
            ) {
                ViewerTopBar(current, files[current.key], onDismiss)
            }
            val event = actions?.eventOf(current.key)
            if (actions != null && event != null) {
                AnimatedVisibility(
                    visible = chrome,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter).then(fade),
                ) {
                    ViewerBottomBar(
                        event,
                        current.item.accountId,
                        actions,
                        Modifier.onSizeChanged { bottomBarHeight = it.height },
                    )
                }
            }
        }
    }
}

/**
 * The viewer window's system bars: shown along with the viewer's own bars ([shown]), hidden
 * otherwise so the picture has the whole screen (a swipe from the edge shows them for a moment).
 * Light icons on the black. They are the viewer window's own, so the chat's are as they were as
 * soon as it closes.
 */
@Composable
private fun ViewerSystemBars(shown: Boolean) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    DisposableEffect(controller) {
        // Nothing dims the chat behind: it shows through as a picture is dragged away to close.
        window.setDimAmount(0f)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
    LaunchedEffect(controller, shown) {
        if (shown) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/**
 * Room for the system bars and the display cutout, the same while the bars are hidden: the
 * viewer's own bars stay in place when the system's come and go.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun viewerInsets(): WindowInsets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)

/**
 * One photo or video of the viewer. Photos load on the neighbouring pages too; a video loads and
 * plays only on the [active] page (the others show its thumbnail). [onTap]: a tap on it (a video's
 * player reports its controls coming and going instead, [onControls]). A picture dragged up or down
 * closes the viewer ([onDismiss], [onDismissProgress]). [bottomInset]: kept clear under a video for
 * its controls (the viewer's bottom bar is there).
 */
@Composable
private fun ViewerPageContent(
    page: ViewerPage,
    active: Boolean,
    files: MutableMap<String, File>,
    onTap: () -> Unit,
    onControls: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onDismissProgress: (Float) -> Unit,
    bottomInset: Dp,
) {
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
    val tap by rememberUpdatedState(onTap)
    Box(Modifier.fillMaxSize()) {
        when {
            file != null && !video -> ZoomableImage(
                file,
                active,
                inPager = true,
                onTap = onTap,
                onDismiss = onDismiss,
                onDismissProgress = onDismissProgress,
            )
            file != null && active -> VideoPlayer(
                file,
                loop = media.isGif,
                onControls = onControls,
                modifier = Modifier.padding(bottom = bottomInset),
            )
            else -> Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = { tap() }) }) {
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
            .windowInsetsPadding(viewerInsets().only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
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
 * one when it has loaded. A tap hides or shows the bars; dragging it up or down closes it.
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
    var chrome by remember { mutableStateOf(true) }
    val dismissing = remember { mutableFloatStateOf(0f) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        ViewerSystemBars(shown = chrome)
        Box(Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 1f - dismissing.floatValue) }) {
            val file = full ?: small
            if (file != null) {
                ZoomableImage(
                    file,
                    onTap = { chrome = !chrome },
                    onDismiss = onDismiss,
                    onDismissProgress = { dismissing.floatValue = it },
                )
            }
            if (loading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            }
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter).graphicsLayer { alpha = 1f - dismissing.floatValue },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.4f))
                        .windowInsetsPadding(viewerInsets().only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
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
}

/**
 * Plays a downloaded video with the standard controls. [onControls]: they were shown or hidden (a
 * tap on the video does that, and they hide by themselves while it plays).
 */
@Composable
private fun VideoPlayer(file: File, loop: Boolean = false, onControls: (Boolean) -> Unit = {}, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }
    val controls by rememberUpdatedState(onControls)
    DisposableEffect(file) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true
        // GIFs play over and over, as GIFs do.
        if (loop) player.repeatMode = Player.REPEAT_MODE_ONE
        onDispose { player.release() }
    }
    AndroidView(
        factory = {
            PlayerView(it).apply {
                this.player = player
                setControllerVisibilityListener(
                    PlayerView.ControllerVisibilityListener { visibility -> controls(visibility == View.VISIBLE) },
                )
            }
        },
        onRelease = { it.setControllerVisibilityListener(null as PlayerView.ControllerVisibilityListener?) },
        modifier = modifier.fillMaxSize(),
    )
}

/** Older photos and videos start loading this many pages before the oldest loaded one. */
private const val PRELOAD_PAGES = 5

/** Gallery pages loaded one after another while still near the oldest (some have none to show). */
private const val MAX_LOADS_IN_A_ROW = 3
