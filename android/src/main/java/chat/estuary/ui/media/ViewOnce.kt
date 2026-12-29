package chat.estuary.ui.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.net.Uri
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import chat.estuary.resources.*
import chat.estuary.core.MediaKind
import coil3.compose.AsyncImage
import org.jetbrains.compose.resources.stringResource
import java.io.File

/** The one viewing, full screen, with screenshots and screen recording blocked. */
@Composable
fun AndroidViewOnceViewer(path: String, kind: MediaKind, caption: String, onClose: () -> Unit) {
    val file = remember(path) { File(path) }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { }
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (kind != MediaKind.IMAGE) {
                OncePlayback(file, audioOnly = kind == MediaKind.AUDIO, onClose = onClose)
                if (kind == MediaKind.AUDIO) {
                    Text(stringResource(Res.string.wa_view_once_voice), color = Color.White, modifier = Modifier.align(Alignment.Center))
                }
            } else {
                AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing),
            ) { Icon(Icons.Default.Close, stringResource(Res.string.action_close), tint = Color.White) }
            if (caption.isNotBlank()) {
                Text(
                    caption,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun OncePlayback(file: File, audioOnly: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val player = remember(file) { chat.estuary.media.Players.exoPlayer(context) }
    val close by rememberUpdatedState(onClose)
    DisposableEffect(player) {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (audioOnly && playbackState == Player.STATE_ENDED) close()
            }
        })
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true
        onDispose { player.release() }
    }
    if (!audioOnly) {
        AndroidView(
            factory = { PlayerView(it).apply { this.player = player } },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
