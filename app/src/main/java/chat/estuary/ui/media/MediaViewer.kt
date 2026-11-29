package chat.estuary.ui.media

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import chat.estuary.core.CoreException
import kotlinx.coroutines.launch
import java.io.File

/** A picture (zoomable) or video, full screen on black, with share and save. */
@Composable
fun MediaViewer(item: ViewerItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val media = item.media
    val handle = rememberMedia(item.accountId, media.source, auto = true)
    val preview = rememberMedia(item.accountId, media.thumbnail)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val file = handle?.file
            when {
                file != null && item is ViewerItem.Video -> VideoPlayer(file, loop = media.isGif)
                file != null -> ZoomableImage(file)
                else -> {
                    preview?.file?.let {
                        AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    }
                    when (val state = handle?.state) {
                        is MediaLoad.Failed -> Text(state.message, color = Color.White, modifier = Modifier.align(Alignment.Center))
                        else -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                    }
                }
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
                Text(
                    media.filename.orEmpty(),
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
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

/** Pinch to zoom, drag to pan, double-tap to zoom in or back out. */
@Composable
private fun ZoomableImage(file: File) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    AsyncImage(
        model = file,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) {
                        scale = 1f
                        offset = Offset.Zero
                    } else {
                        scale = 2.5f
                    }
                })
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 6f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    )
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
