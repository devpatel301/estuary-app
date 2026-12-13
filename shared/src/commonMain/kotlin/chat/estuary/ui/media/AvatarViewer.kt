package chat.estuary.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import chat.estuary.app.LocalApp
import chat.estuary.core.CoreException
import chat.estuary.platform.FullScreenDialog
import chat.estuary.platform.viewerInsets
import chat.estuary.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * A profile picture full screen on black, zoomable: the small one at once, then the full-size
 * one when it has loaded. A tap hides or shows the bars; dragging it up or down closes it.
 */
@Composable
fun AvatarViewer(accountId: String, avatarUrl: String, name: String, small: String?, onDismiss: () -> Unit) {
    val platform = LocalApp.current.platform
    val app = LocalApp.current
    var loading by remember { mutableStateOf(true) }
    val full by produceState<String?>(null, accountId, avatarUrl) {
        value = try {
            app.core.get().loadFullAvatar(accountId, avatarUrl)
        } catch (_: CoreException) {
            null
        }
        loading = false
    }
    var chrome by remember { mutableStateOf(true) }
    val dismissing = remember { mutableFloatStateOf(0f) }
    FullScreenDialog(onDismissRequest = onDismiss, systemBarsShown = chrome) {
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
                        Icon(Icons.Default.Close, stringResource(Res.string.action_close), tint = Color.White)
                    }
                    Text(name, color = Color.White, maxLines = 1, modifier = Modifier.weight(1f))
                    if (file != null) {
                        IconButton(onClick = { platform.shareFile(file, "image/jpeg") }) {
                            Icon(Icons.Default.Share, stringResource(Res.string.media_share), tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}
