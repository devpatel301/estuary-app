package chat.estuary.ui.timeline

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.RecentSticker
import chat.estuary.core.userMessage
import chat.estuary.ui.media.MediaLoad
import chat.estuary.ui.media.rememberMedia
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends one of WhatsApp's recent stickers (see [RecentStickerGrid]). */
typealias SendRecentSticker = (RecentSticker) -> Unit

/** WhatsApp: the stickers sent or received recently, newest first; tapping one sends it. */
@Composable
fun RecentStickerGrid(accountId: String, onSend: SendRecentSticker) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    var stickers by remember(accountId) { mutableStateOf<List<RecentSticker>?>(null) }
    var failed by remember(accountId) { mutableStateOf<String?>(null) }
    LaunchedEffect(accountId) {
        stickers = try {
            app.core.get().recentStickers(accountId)
        } catch (e: CoreException) {
            failed = e.userMessage()
            emptyList()
        }
    }
    val list = stickers
    when {
        list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        list.isEmpty() -> Text(
            failed ?: stringResource(R.string.stickers_recent_none),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(24.dp),
        )
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(80.dp),
            contentPadding = PaddingValues(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(list, key = { it.source }) { sticker ->
                val handle = rememberMedia(accountId, sticker.source)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(4.dp)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSend(sticker) },
                ) {
                    val file = handle?.file
                    when {
                        file != null -> AsyncImage(
                            model = file,
                            contentDescription = stringResource(R.string.media_sticker),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        handle?.state is MediaLoad.Failed -> Icon(
                            painterResource(R.drawable.ic_sticker),
                            contentDescription = stringResource(R.string.media_sticker),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

/**
 * Sends [sticker] to the WhatsApp chat [chat] in the app's scope (so it carries on if the chat
 * closes). Problems show as a toast.
 */
fun sendRecentSticker(app: EstuaryApplication, chat: ChatRef, sticker: RecentSticker, replyTo: String?) {
    app.appScope.launch {
        try {
            app.core.get().sendRecentSticker(chat, sticker.source, replyTo)
        } catch (e: CoreException) {
            withContext(Dispatchers.Main) {
                Toast.makeText(app, e.userMessage().ifBlank { app.getString(R.string.sticker_send_failed) }, Toast.LENGTH_LONG).show()
            }
        }
    }
}
