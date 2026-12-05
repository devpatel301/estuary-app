package chat.estuary.ui.timeline

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.insert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.EventContent
import chat.estuary.core.ImagePack
import chat.estuary.core.LinkPreview
import chat.estuary.core.MessageBody
import chat.estuary.core.MessageSearchHit
import chat.estuary.core.NetworkKind
import chat.estuary.core.PackImage
import chat.estuary.core.TimelineEvent
import chat.estuary.ui.common.formatChatTimestamp
import chat.estuary.ui.media.rememberAvatarFile
import chat.estuary.core.userMessage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.launch
import chat.estuary.notifications.ChatTarget
import chat.estuary.ui.search.snippetText

// --- Link previews -------------------------------------------------------------------------------

/** Previews fetched this session (a missing one is cached as `null` too). */
private object LinkPreviews {
    val cache = ConcurrentHashMap<String, Result<LinkPreview?>>()
}

private val FIRST_URL = Regex("""https?://[^\s<>"]+[^\s<>"'.,;:!?)\]}]""", RegexOption.IGNORE_CASE)

/** App-wide choice: Matrix link previews in encrypted rooms (the homeserver sees the link). */
object PreviewPrefs {
    private const val PREFS = "privacy"
    private const val KEY = "previews_in_encrypted"
    fun inEncrypted(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setInEncrypted(context: Context, on: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
}

/**
 * The preview under a message with a link: the one sent with it (WhatsApp), or one made by the
 * homeserver (Matrix; in encrypted rooms only if the user allowed it).
 */
@Composable
fun LinkPreviewCard(event: TimelineEvent, chat: ChatRef) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val body = (event.content as? EventContent.Message)?.body as? MessageBody.Text ?: return
    val url = remember(body.text) { FIRST_URL.find(body.text)?.value } ?: return
    if (parseMatrixLink(url) != null) return
    val preview by produceState(event.linkPreview ?: LinkPreviews.cache[url]?.getOrNull(), url, event.linkPreview) {
        if (event.linkPreview != null || chat.network != NetworkKind.MATRIX) return@produceState
        val cached = LinkPreviews.cache[url]
        if (cached != null) {
            value = cached.getOrNull()
            return@produceState
        }
        val result = runCatching { app.core.get().linkPreview(chat, url, PreviewPrefs.inEncrypted(context)) }
        LinkPreviews.cache[url] = result
        value = result.getOrNull()
    }
    val shown = preview ?: return
    val uriHandler = LocalUriHandler.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        onClick = { runCatching { uriHandler.openUri(shown.url) } },
        modifier = Modifier.padding(top = 6.dp).widthIn(max = 300.dp),
    ) {
        Column {
            val bytes = shown.image
            if (bytes != null) {
                val bitmap = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
                if (bitmap != null) {
                    Image(bitmap, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(120.dp))
                }
            } else {
                val file = rememberAvatarFile(chat.accountId, shown.imageUrl)
                if (file != null) {
                    coil3.compose.AsyncImage(
                        model = file,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(120.dp),
                    )
                }
            }
            Column(Modifier.padding(10.dp)) {
                shown.siteName?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                }
                shown.title?.let {
                    Text(it, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                shown.description?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// --- Formatting toolbar ----------------------------------------------------------------------

/** Wraps the selection (or the cursor) in [before] and [after]. */
fun TextFieldState.wrapSelection(before: String, after: String = before) {
    edit {
        val start = selection.min
        val end = selection.max
        insert(end, after)
        insert(start, before)
        selection = if (start == end) TextRange(start + before.length) else TextRange(start + before.length, end + before.length)
    }
}

/** Starts each selected line (or the cursor's line) with [prefix] (`1. ` numbers count up). */
fun TextFieldState.prefixLines(prefix: String) {
    edit {
        val all = toString()
        val lineStart = all.lastIndexOf('\n', (selection.min - 1).coerceAtLeast(0)).let { if (it < 0 || selection.min == 0) 0 else it + 1 }
        var index = lineStart
        var n = 1
        var added = 0
        while (index <= selection.max + added && index <= length) {
            val text = if (prefix == "1. ") "${n++}. " else prefix
            insert(index, text)
            added += text.length
            val next = toString().indexOf('\n', index)
            if (next < 0 || next >= selection.max + added) break
            index = next + 1
        }
    }
}

/**
 * Bold, italic, strikethrough, code, quote and lists over the composer, written the way the
 * network formats: Markdown for Matrix, WhatsApp's own markers there.
 */
@Composable
fun FormattingBar(state: TextFieldState, whatsApp: Boolean) {
    data class Format(val label: String, val style: androidx.compose.ui.text.SpanStyle, val apply: () -> Unit)
    val formats = listOf(
        Format("B", androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold)) {
            state.wrapSelection(if (whatsApp) "*" else "**")
        },
        Format("I", androidx.compose.ui.text.SpanStyle(fontStyle = FontStyle.Italic)) {
            state.wrapSelection(if (whatsApp) "_" else "*")
        },
        Format("S", androidx.compose.ui.text.SpanStyle(textDecoration = TextDecoration.LineThrough)) {
            state.wrapSelection(if (whatsApp) "~" else "~~")
        },
        Format("</>", androidx.compose.ui.text.SpanStyle(fontFamily = FontFamily.Monospace)) {
            state.wrapSelection("`")
        },
        Format("❝", androidx.compose.ui.text.SpanStyle()) { state.prefixLines("> ") },
        Format("•", androidx.compose.ui.text.SpanStyle()) { state.prefixLines(if (whatsApp) "* " else "- ") },
        Format("1.", androidx.compose.ui.text.SpanStyle()) { state.prefixLines("1. ") },
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
    ) {
        formats.forEach { format ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                onClick = format.apply,
            ) {
                Text(
                    androidx.compose.ui.text.AnnotatedString(format.label, format.style),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

// --- Search in a chat ------------------------------------------------------------------------

/** Results of searching this chat; tapping one jumps to it. */
@Composable
fun ChatSearchResults(hits: List<MessageSearchHit>?, searching: Boolean, onOpen: (MessageSearchHit) -> Unit, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier.fillMaxSize()) {
        when {
            searching && hits == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            hits == null -> Unit
            hits.isEmpty() -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.TopCenter) {
                Text(stringResource(R.string.search_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                items(hits, key = { it.eventId }) { hit ->
                    Column(
                        Modifier.fillMaxWidth().clickable { onOpen(hit) }.padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            formatChatTimestamp(hit.timestampMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            snippetText(hit),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// --- Stickers ----------------------------------------------------------------------------------

/** The image packs' stickers (Matrix), by pack; tapping one sends it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickerSheet(accountId: String, load: suspend () -> List<ImagePack>, onDismiss: () -> Unit, onSend: (PackImage) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        StickerGrid(accountId, load, onSend)
    }
}

/**
 * The sticker packs (Matrix image packs) as tabs, each a grid; tap one to send it. "Add" puts a
 * picture from the phone in the user's own pack (like Extera Next).
 */
@Composable
fun StickerGrid(accountId: String, load: suspend () -> List<ImagePack>, onSend: (PackImage) -> Unit) {
    var packs by remember { mutableStateOf<List<ImagePack>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext as chat.estuary.EstuaryApplication
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) {
        try {
            packs = load().filter { pack -> pack.images.any { it.isSticker } }
        } catch (e: CoreException) {
            failed = e.message
            packs = emptyList()
        }
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            adding = true
            scope.launch {
                try {
                    addStickerFromUri(app, accountId, uri)
                    reload++
                } catch (e: CoreException) {
                    android.widget.Toast.makeText(context, e.userMessage(), android.widget.Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    android.widget.Toast.makeText(context, R.string.sticker_add_failed, android.widget.Toast.LENGTH_LONG).show()
                } finally {
                    adding = false
                }
            }
        }
    }
    val addButton: @Composable () -> Unit = {
        androidx.compose.material3.AssistChip(
            onClick = {
                pick.launch(
                    androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                    ),
                )
            },
            enabled = !adding,
            label = { Text(stringResource(if (adding) R.string.sticker_adding else R.string.sticker_add)) },
            leadingIcon = { Icon(Icons.Default.Add, null) },
        )
    }
    var selected by remember { mutableStateOf(0) }
    val list = packs
    when {
        list == null -> Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        list.isEmpty() -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(failed ?: stringResource(R.string.stickers_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            addButton()
        }
        else -> Column(Modifier.heightIn(max = 480.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            ) {
                addButton()
                list.forEachIndexed { index, pack ->
                    FilterChip(selected = index == selected, onClick = { selected = index }, label = { Text(pack.name, maxLines = 1) })
                }
            }
            val pack = list[selected.coerceIn(0, list.lastIndex)]
            LazyVerticalGrid(
                columns = GridCells.Adaptive(88.dp),
                contentPadding = PaddingValues(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                items(pack.images.filter { it.isSticker }, key = { pack.id + it.shortcode }) { image ->
                    val file = rememberAvatarFile(accountId, image.url)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(4.dp)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSend(image) },
                    ) {
                        if (file != null) {
                            coil3.compose.AsyncImage(model = file, contentDescription = image.body ?: image.shortcode, modifier = Modifier.fillMaxSize())
                        } else {
                            Text(":${image.shortcode}:", style = MaterialTheme.typography.labelSmall, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

// --- Private replies ---------------------------------------------------------------------------

/** "Reply privately": the group message being answered in a direct chat. */
data class PrivateReply(val fromChat: ChatRef, val event: TimelineEvent)

/** What a message bubble needs from its chat: the chat, which messages are starred, sender taps. */
class BubbleExtras(val chat: ChatRef, val starred: Set<String>, val onSender: (TimelineEvent) -> Unit)

val LocalBubbleExtras = androidx.compose.runtime.compositionLocalOf<BubbleExtras?> { null }

/**
 * "Reply privately" to a group message: opens the direct chat with its sender, whose composer
 * then quotes it (the reply bar). WhatsApp sends it as a native private reply; Matrix, which has
 * no cross-room replies, with a quote of it (shown by Estuary as the same box) and a link to it.
 */
fun replyPrivately(app: EstuaryApplication, chat: ChatRef, event: TimelineEvent) {
    if (event.eventId == null) return
    app.appScope.launch {
        try {
            val direct = app.core.get().openDirectChat(chat.accountId, event.senderId)
            app.putPrivateReply(direct.chat, PrivateReply(chat, event))
            app.requestOpenChat(ChatTarget(direct.chat, direct.name, direct.isDirect))
        } catch (e: CoreException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(app, e.userMessage(), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** Opens (joining if needed) a Matrix room from a link, at message [eventId] if given. */
fun openMatrixRoom(app: EstuaryApplication, accountId: String, target: String, eventId: String?) {
    app.appScope.launch {
        try {
            val room = app.core.get().startChat(accountId, target)
            app.requestOpenChat(ChatTarget(room.chat, room.name, room.isDirect))
            if (eventId != null) app.pendingFocus.value = room.chat to eventId
        } catch (e: CoreException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(app, e.userMessage(), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
}
