package chat.estuary.ui.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.Member
import chat.estuary.core.Mention
import chat.estuary.ui.timeline.MentionSuggestions
import chat.estuary.ui.timeline.everyoneMention
import chat.estuary.ui.timeline.mentionQuery
import chat.estuary.core.MediaKind
import chat.estuary.core.MediaUpload
import chat.estuary.core.NetworkKind
import chat.estuary.core.userMessage
import chat.estuary.media.GifToMp4
import chat.estuary.media.MediaPrep
import chat.estuary.media.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One picked file on its way out: its caption (with the people tagged in it) and, for pictures,
 * the edited version.
 */
class Draft(val uri: Uri, val mime: String) {
    var caption by mutableStateOf("")
    val mentions = mutableStateListOf<Mention>()
    var edited by mutableStateOf<Bitmap?>(null)
    val isImage get() = mime.startsWith("image/") && mime != "image/gif"
    val isVideo get() = mime.startsWith("video/")

    /** The tagged people still in the caption. */
    fun captionMentions(): List<Mention> = mentions.filter { caption.contains(it.text) }.distinct()
}

/** What tagging people in captions needs: the chat's account and members, and its kind. */
class CaptionMentions(
    val accountId: String,
    val searchMembers: suspend (String) -> List<Member>,
    val whatsApp: Boolean,
    val isDirect: Boolean,
)

/** Preview of what will be sent: swipe through it, add captions, edit pictures, choose HD. */
@Composable
fun SendMediaDialog(
    uris: List<Uri>,
    onDismiss: () -> Unit,
    onSend: (List<Draft>, hd: Boolean) -> Unit,
    /** The first file's caption to start with (e.g. text shared along with it). */
    caption: String? = null,
    /** "@" in a caption suggests people (and everyone) when given. */
    mentionsIn: CaptionMentions? = null,
) {
    val context = LocalContext.current
    val drafts = remember(uris) {
        mutableStateListOf<Draft>().apply {
            uris.forEach { add(Draft(it, context.contentResolver.getType(it) ?: "application/octet-stream")) }
            caption?.let { firstOrNull()?.caption = it }
        }
    }
    if (drafts.isEmpty()) {
        onDismiss()
        return
    }
    val pager = rememberPagerState { drafts.size }
    val scope = rememberCoroutineScope()
    // Settings › Media › Send photos in HD.
    var hd by remember { mutableStateOf((context.applicationContext as EstuaryApplication).prefs.current.sendHd) }
    var editing by remember { mutableStateOf<Pair<Draft, Bitmap>?>(null) }
    val current = drafts.getOrNull(pager.currentPage)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.action_cancel), tint = Color.White) }
                Text(
                    if (drafts.size > 1) "${pager.currentPage + 1} / ${drafts.size}" else "",
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                if (current?.isImage == true) {
                    IconButton(onClick = {
                        scope.launch {
                            val bitmap = current.edited ?: withContext(Dispatchers.IO) {
                                runCatching { MediaPrep.decode(context, current.uri, 2048) }.getOrNull()
                            }
                            if (bitmap != null) editing = current to bitmap
                        }
                    }) { Icon(Icons.Default.Edit, stringResource(R.string.editor_title), tint = Color.White) }
                }
            }
            HorizontalPager(pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
                DraftPreview(drafts[page])
            }
            if (drafts.size > 1) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    itemsIndexed(drafts) { index, draft ->
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(if (index == pager.currentPage) 2.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                                .clickable { scope.launch { pager.animateScrollToPage(index) } },
                        ) { DraftPreview(draft, small = true) }
                    }
                }
            }
            if (mentionsIn != null && current != null) {
                CaptionMentionSuggestions(current, mentionsIn)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                OutlinedTextField(
                    value = current?.caption.orEmpty(),
                    onValueChange = { current?.caption = it },
                    placeholder = { Text(stringResource(R.string.media_caption)) },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.White.copy(alpha = 0.6f),
                        unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                        focusedPlaceholderColor = Color.White.copy(alpha = 0.6f),
                        unfocusedPlaceholderColor = Color.White.copy(alpha = 0.6f),
                        cursorColor = Color.White,
                    ),
                    modifier = Modifier.weight(1f),
                )
                if (drafts.any { it.isImage || it.isVideo }) {
                    FilterChip(
                        selected = hd,
                        onClick = { hd = !hd },
                        label = { Text("HD") },
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                FilledIconButton(
                    onClick = { onSend(drafts.toList(), hd) },
                    modifier = Modifier.padding(start = 8.dp).size(52.dp),
                ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.composer_send)) }
            }
        }
    }
    editing?.let { (draft, bitmap) ->
        ImageEditor(
            original = bitmap,
            onDone = { result ->
                draft.edited = result
                editing = null
            },
            onCancel = { editing = null },
        )
    }
}

@Composable
private fun DraftPreview(draft: Draft, small: Boolean = false) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            draft.edited != null -> androidx.compose.foundation.Image(
                draft.edited!!.asImageBitmap(),
                contentDescription = null,
                contentScale = if (small) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            draft.mime.startsWith("image/") -> AsyncImage(
                model = draft.uri,
                contentDescription = null,
                contentScale = if (small) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
            draft.isVideo -> {
                val frame by produceState<Bitmap?>(null, draft.uri) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            MediaMetadataRetriever().run {
                                setDataSource(context, draft.uri)
                                getFrameAtTime(0).also { release() }
                            }
                        }.getOrNull()
                    }
                }
                frame?.let {
                    androidx.compose.foundation.Image(
                        it.asImageBitmap(),
                        contentDescription = null,
                        contentScale = if (small) ContentScale.Crop else ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!small) {
                    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f)) {
                        Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.padding(12.dp).size(36.dp))
                    }
                }
            }
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(R.drawable.ic_file), null, tint = Color.White, modifier = Modifier.size(if (small) 24.dp else 72.dp))
                if (!small) {
                    Text(
                        remember(draft.uri) { MediaPrep.displayName(context, draft.uri) },
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * Prepares (compresses) and sends [drafts] one by one in the app's scope, so it carries on if
 * the chat is closed. Problems show as a toast.
 */
/** People (and everyone) matching the "@…" being typed in [draft]'s caption, above it. */
@Composable
private fun CaptionMentionSuggestions(draft: Draft, mentionsIn: CaptionMentions) {
    val query = mentionQuery(draft.caption)
    var members by remember(draft) { mutableStateOf<List<Member>>(emptyList()) }
    LaunchedEffect(query, draft) {
        members = if (query == null) {
            emptyList()
        } else {
            kotlinx.coroutines.delay(150)
            try {
                mentionsIn.searchMembers(query)
            } catch (_: CoreException) {
                emptyList()
            }
        }
    }
    if (query == null) return
    fun pick(mention: Mention) {
        draft.caption = draft.caption.substring(0, draft.caption.lastIndexOf('@')) + mention.text + " "
        draft.mentions += mention
        members = emptyList()
    }
    Box(Modifier.padding(horizontal = 12.dp)) {
        MentionSuggestions(
            members = members,
            accountId = mentionsIn.accountId,
            onPick = { member -> pick(Mention(member.userId, "@" + member.name)) },
            everyone = everyoneMention(query, mentionsIn.whatsApp, mentionsIn.isDirect),
            onPickEveryone = ::pick,
        )
    }
}

fun sendDrafts(app: EstuaryApplication, chat: ChatRef, drafts: List<Draft>, hd: Boolean, replyTo: String?) {
    app.appScope.launch {
        val timeline = try {
            app.core.get().openTimeline(chat)
        } catch (e: CoreException) {
            toast(app, e.userMessage())
            return@launch
        }
        try {
            drafts.forEachIndexed { i, draft ->
                // WhatsApp shows GIFs only as videos marked to play like GIFs.
                if (chat.network == NetworkKind.WHATS_APP && draft.mime == "image/gif" && draft.edited == null) {
                    val gif = GifToMp4.prepare(app, draft.uri, draft.caption.takeIf { it.isNotBlank() }, replyTo.takeIf { i == 0 })
                        ?.copy(captionMentions = draft.captionMentions())
                    if (gif != null) {
                        try {
                            app.core.get().sendGif(chat, gif)
                        } catch (e: CoreException) {
                            toast(app, e.userMessage())
                        }
                        return@forEachIndexed
                    }
                    // Couldn't convert it: it goes as a picture (only its first frame shows).
                }
                val upload = try {
                    MediaPrep.prepare(app, draft.uri, draft.caption.takeIf { it.isNotBlank() }, hd, draft.edited, replyTo.takeIf { i == 0 })
                        .copy(captionMentions = draft.captionMentions())
                } catch (e: Exception) {
                    toast(app, app.getString(R.string.media_prepare_failed))
                    return@forEachIndexed
                }
                try {
                    timeline.sendMedia(upload)
                } catch (e: CoreException) {
                    toast(app, e.userMessage())
                }
            }
        } finally {
            timeline.close()
        }
    }
}

/**
 * Sends a GIF or sticker picked in the keyboard right away. Matrix gets it as it is; WhatsApp gets
 * stickers as WebP stickers and GIFs as videos that play like GIFs (as pictures if converting
 * one fails).
 */
fun sendKeyboardContent(app: EstuaryApplication, chat: ChatRef, uri: Uri, replyTo: String?) {
    app.appScope.launch {
        if (chat.network == NetworkKind.WHATS_APP && app.contentResolver.getType(uri) == "image/gif") {
            val gif = GifToMp4.prepare(app, uri, null, replyTo)
            if (gif != null) {
                try {
                    app.core.get().sendGif(chat, gif)
                } catch (e: CoreException) {
                    toast(app, e.userMessage())
                }
                return@launch
            }
        }
        val upload = try {
            val mime = app.contentResolver.getType(uri) ?: "image/png"
            when {
                mime == "image/gif" -> MediaPrep.prepareOriginal(app, uri, mime, MediaKind.IMAGE, replyTo)
                chat.network == NetworkKind.WHATS_APP -> MediaPrep.prepareWhatsAppSticker(app, uri, replyTo)
                else -> MediaPrep.prepareOriginal(app, uri, mime, MediaKind.IMAGE, replyTo)
            }
        } catch (e: Exception) {
            toast(app, app.getString(R.string.media_prepare_failed))
            return@launch
        }
        try {
            val timeline = app.core.get().openTimeline(chat)
            try {
                timeline.sendMedia(upload)
            } finally {
                timeline.close()
            }
        } catch (e: CoreException) {
            toast(app, e.userMessage())
        }
    }
}

/** Sends a recorded voice note. */
fun sendVoice(app: EstuaryApplication, chat: ChatRef, recording: Recording, replyTo: String?) {
    app.appScope.launch {
        try {
            val timeline = app.core.get().openTimeline(chat)
            try {
                timeline.sendMedia(
                    MediaUpload(
                        path = recording.file.absolutePath,
                        filename = "voice-message.ogg",
                        // WhatsApp recognises voice notes by this exact type.
                        mimetype = if (chat.network == NetworkKind.WHATS_APP) "audio/ogg; codecs=opus" else "audio/ogg",
                        kind = MediaKind.AUDIO,
                        durationMs = recording.durationMs.toULong(),
                        isVoice = true,
                        waveform = recording.waveform,
                        replyTo = replyTo,
                    ),
                )
            } finally {
                timeline.close()
            }
        } catch (e: CoreException) {
            toast(app, e.userMessage())
        }
    }
}

private suspend fun toast(context: Context, message: String) = withContext(Dispatchers.Main) {
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
