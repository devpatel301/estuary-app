package chat.estuary.ui.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.app.LocalApp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import chat.estuary.resources.*
import chat.estuary.core.CoreException
import chat.estuary.core.MediaInfo
import chat.estuary.core.MediaKind
import chat.estuary.core.MessageBody
import chat.estuary.core.userMessage
import chat.estuary.ui.common.viewOnceLabel
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * WhatsApp view-once media that arrived with its file. A tap opens it in a dedicated viewer
 * with no export actions. Once that closes, the core marks
 * it opened, tells the sender and deletes the file, and the bubble turns into "Opened".
 * View-once messages that can't be opened here arrive as placeholders instead (see
 * `whatsAppPlaceholder`).
 */
@Composable
fun ViewOnceMedia(body: MessageBody.Media, media: MediaInfo, accountId: String) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<String?>(null) }
    val content = LocalContentColor.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(min = 200.dp, max = 300.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(content.copy(alpha = 0.08f))
            .mediaClickable(enabled = !loading && opened == null) {
                loading = true
                failure = null
                scope.launch {
                    try {
                        opened = app.core.get().whatsappOpenViewOnce(accountId, media.source)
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
            Text(viewOnceLabel(body.kind), style = MaterialTheme.typography.bodyMedium)
            Text(
                failure ?: stringResource(
                    if (body.kind == MediaKind.AUDIO) Res.string.wa_view_once_listen else Res.string.wa_view_once_tap,
                ),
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
                    app.mediaTools.discard(file)
                }
            }
        }
        app.mediaViews.ViewOnce(file, kind = body.kind, caption = body.caption) { opened = null }
    }
}
