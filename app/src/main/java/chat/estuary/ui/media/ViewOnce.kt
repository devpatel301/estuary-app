package chat.estuary.ui.media

import android.net.Uri
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CoreException
import chat.estuary.core.MediaInfo
import chat.estuary.core.MediaKind
import chat.estuary.core.MessageBody
import chat.estuary.core.userMessage
import chat.estuary.ui.common.viewOnceLabel
import kotlinx.coroutines.launch
import java.io.File

/**
 * A view-once photo or video (WhatsApp) that can be opened here: no preview, just what it is.
 * A tap downloads it and shows it full screen (no screenshots); once that closes, the core marks
 * it opened, tells the sender and deletes the file, and the bubble turns into "Opened".
 * View-once messages that can't be opened here arrive as placeholders instead (see
 * `whatsAppPlaceholder`).
 */
@Composable
fun ViewOnceMedia(body: MessageBody.Media, media: MediaInfo, accountId: String) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<File?>(null) }
    val content = LocalContentColor.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(min = 200.dp, max = 300.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(content.copy(alpha = 0.08f))
            .clickable(enabled = !loading && opened == null) {
                loading = true
                failure = null
                scope.launch {
                    try {
                        opened = File(app.core.get().whatsappOpenViewOnce(accountId, media.source))
                    } catch (e: CoreException) {
                        failure = e.userMessage()
                    }
                    loading = false
                }
            }
            .padding(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp)) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
            } else {
                // WhatsApp's mark for view once: a "1" in a circle.
                Surface(shape = CircleShape, color = Color.Transparent, border = BorderStroke(2.dp, content), modifier = Modifier.size(28.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("1", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        Column(Modifier.padding(start = 10.dp)) {
            Text(LocalResources.current.viewOnceLabel(body.kind), style = MaterialTheme.typography.bodyMedium)
            Text(
                failure ?: stringResource(R.string.wa_view_once_tap),
                style = MaterialTheme.typography.labelSmall,
                color = if (failure != null) MaterialTheme.colorScheme.error else content.copy(alpha = 0.7f),
                maxLines = 2,
            )
        }
    }
    opened?.let { file ->
        // However the viewer goes away (closed, or the chat left), it was seen.
        DisposableEffect(file) {
            onDispose {
                app.appScope.launch {
                    try {
                        app.core.get().whatsappCloseViewOnce(accountId, media.source)
                    } catch (_: CoreException) {
                        // Opened already, or the account is gone: nothing left to do.
                    }
                    file.delete()
                }
            }
        }
        ViewOnceViewer(file, isVideo = body.kind == MediaKind.VIDEO, caption = body.caption) { opened = null }
    }
}

/** The one viewing, full screen, with screenshots and screen recording blocked. */
@Composable
private fun ViewOnceViewer(file: File, isVideo: Boolean, caption: String, onClose: () -> Unit) {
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
            if (isVideo) {
                OnceVideo(file)
            } else {
                AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing),
            ) { Icon(Icons.Default.Close, stringResource(R.string.action_close), tint = Color.White) }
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
private fun OnceVideo(file: File) {
    val context = LocalContext.current
    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(file) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.playWhenReady = true
        onDispose { player.release() }
    }
    AndroidView(
        factory = { PlayerView(it).apply { this.player = player } },
        modifier = Modifier.fillMaxSize(),
    )
}
