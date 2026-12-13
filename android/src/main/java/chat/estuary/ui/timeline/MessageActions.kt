package chat.estuary.ui.timeline

import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.AppPopup
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import chat.estuary.ui.common.InitialsAvatar
import androidx.compose.ui.window.Dialog
import chat.estuary.ui.emoji.EmojiGrid
import chat.estuary.ui.emoji.EmojiPrefs
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ImagePack
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.EventContent
import chat.estuary.core.MediaKind
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.core.ReactionGroup
import chat.estuary.core.SendState
import chat.estuary.core.TimelineEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reactions offered first, like other messengers. */

/** The plain text of a text message, for copying and editing. */
fun TimelineEvent.plainText(): String? = when (val body = (content as? EventContent.Message)?.body) {
    is MessageBody.Text -> body.text
    is MessageBody.Emote -> body.text
    is MessageBody.Notice -> body.text
    is MessageBody.Media -> body.caption.takeIf { it.isNotBlank() }
    else -> null
}

/** Long-press options of a message: react, reply, copy, edit, delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageActionsSheet(
    event: TimelineEvent,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onThread: (() -> Unit)? = null,
    onForward: (() -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    isPinned: Boolean = false,
    onPin: (() -> Unit)? = null,
    onHistory: (() -> Unit)? = null,
    onSource: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDiscard: (() -> Unit)? = null,
    isStarred: Boolean = false,
    onStar: (() -> Unit)? = null,
    onDeleteForMe: (() -> Unit)? = null,
    onReplyPrivately: (() -> Unit)? = null,
    /** "Message info": when it was sent, who received and read it. */
    onInfo: (() -> Unit)? = null,
    /** Matrix: the image packs, for reacting with custom emoji. */
    imagePacks: (suspend () -> List<ImagePack>)? = null,
    accountId: String = "",
) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val sent = event.eventId != null
    val text = event.plainText()
    // Android's translation, or an app that translates (see Translation).
    val canTranslate = remember { Translation.available(context) }
    // Matrix messages have links (matrix.to permalinks) to share.
    val linkChat = LocalBubbleExtras.current?.chat?.takeIf { it.network == NetworkKind.MATRIX }
    val editable = event.canEdit && sent && (event.content as? EventContent.Message)?.body.let {
        it is MessageBody.Text || it is MessageBody.Emote || it is MessageBody.Notice
    }
    // The six quick reactions: the user's own or their most used (Settings › Preferences).
    val emojiContext = LocalContext.current
    val emojiPrefs = remember { EmojiPrefs(emojiContext) }
    val quick = remember { emojiPrefs.quickReactions() }
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            if (sent) {
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    val own = event.reactions.filter { it.isOwn }.map { it.key }.toSet()
                    quick.forEach { emoji ->
                        Surface(
                            shape = CircleShape,
                            color = if (emoji in own) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                            onClick = {
                                if (emoji !in own) emojiPrefs.usedReaction(emoji)
                                onReact(emoji)
                                onDismiss()
                            },
                        ) {
                            Text(emoji, fontSize = 26.sp, modifier = Modifier.padding(8.dp))
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        onClick = { picking = true },
                    ) {
                        Icon(
                            Icons.Default.Add,
                            stringResource(R.string.message_more_reactions),
                            modifier = Modifier.padding(10.dp).size(22.dp),
                        )
                    }
                }
            }
            if (event.canReply && sent) {
                Option(stringResource(R.string.message_reply), { Icon(painterResource(R.drawable.ic_reply), null) }) {
                    onReply()
                    onDismiss()
                }
            }
            if (text != null) {
                Option(stringResource(R.string.message_copy), { Icon(painterResource(R.drawable.ic_copy), null) }) {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.message_copy), text))
                    Toast.makeText(context, R.string.message_copied, Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            }
            if (text != null && canTranslate) {
                Option(stringResource(R.string.message_translate), { Icon(painterResource(R.drawable.ic_translate), null) }) {
                    val app = context.applicationContext as EstuaryApplication
                    Translation.translate(app, app.appScope, text)
                    onDismiss()
                }
            }
            if (linkChat != null && sent) {
                Option(stringResource(R.string.message_copy_link), { Icon(painterResource(R.drawable.ic_link), null) }) {
                    copyMessageLink(context, linkChat, event)
                    onDismiss()
                }
            }
            if (editable) {
                Option(stringResource(R.string.message_edit), { Icon(Icons.Default.Edit, null) }) {
                    onEdit()
                    onDismiss()
                }
            }
            if (onRetry != null) {
                Option(stringResource(R.string.message_retry), { Icon(painterResource(R.drawable.ic_forward), null) }) {
                    onRetry()
                    onDismiss()
                }
            }
            if (onDiscard != null) {
                // Still sending: it goes at once, and is deleted for everyone should it still arrive.
                val label = if (event.sendState is SendState.Failed) R.string.message_discard else R.string.message_discard_sending
                Option(stringResource(label), { Icon(Icons.Default.Delete, null) }) {
                    onDiscard()
                    onDismiss()
                }
            }
            if (onThread != null && sent) {
                Option(stringResource(R.string.message_thread), { Icon(painterResource(R.drawable.ic_thread), null) }) {
                    onThread()
                    onDismiss()
                }
            }
            if (onReplyPrivately != null && sent) {
                Option(stringResource(R.string.message_reply_privately), { Icon(painterResource(R.drawable.ic_reply), null) }) {
                    onReplyPrivately()
                    onDismiss()
                }
            }
            if (onDeleteForMe != null && sent) {
                Option(stringResource(R.string.message_delete_for_me), { Icon(Icons.Default.Delete, null) }) {
                    onDeleteForMe()
                    onDismiss()
                }
            }
            if (onStar != null && sent) {
                Option(
                    stringResource(if (isStarred) R.string.message_unstar else R.string.message_star),
                    { Icon(Icons.Default.Star, null) },
                ) {
                    onStar()
                    onDismiss()
                }
            }
            if (onForward != null && sent) {
                Option(stringResource(R.string.message_forward), { Icon(painterResource(R.drawable.ic_forward), null) }) {
                    onForward()
                    onDismiss()
                }
            }
            // A Matrix photo or sticker: into the user's own sticker pack.
            val picture = (event.content as? EventContent.Message)?.body as? MessageBody.Media
            val pictureMedia = picture?.media
            val source = pictureMedia?.source
            if (linkChat != null && sent && source != null &&
                (picture.kind == MediaKind.IMAGE || picture.kind == MediaKind.STICKER)
            ) {
                val app = context.applicationContext as EstuaryApplication
                Option(stringResource(R.string.sticker_save), { Icon(painterResource(R.drawable.ic_image), null) }) {
                    onDismiss()
                    app.appScope.launch {
                        val result = runCatching {
                            val path = app.core.get().loadMedia(linkChat.accountId, source)
                            addStickerFromFile(app, linkChat.accountId, java.io.File(path), pictureMedia.filename ?:picture.caption.takeIf { it.isNotBlank() })
                        }
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            Toast.makeText(
                                app,
                                if (result.isSuccess) R.string.sticker_saved else R.string.sticker_add_failed,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            }
            if (onSelect != null && sent) {
                Option(stringResource(R.string.message_select), { Icon(painterResource(R.drawable.ic_copy), null) }) {
                    onSelect()
                    onDismiss()
                }
            }
            if (onPin != null && sent) {
                Option(
                    stringResource(if (isPinned) R.string.message_unpin else R.string.message_pin),
                    { Icon(painterResource(R.drawable.ic_pin), null) },
                ) {
                    onPin()
                    onDismiss()
                }
            }
            if (onInfo != null && sent) {
                Option(stringResource(R.string.message_info), { Icon(Icons.Default.Info, null) }) {
                    onInfo()
                    onDismiss()
                }
            }
            if (onHistory != null && event.isEdited && sent) {
                Option(stringResource(R.string.message_history), { Icon(painterResource(R.drawable.ic_history), null) }) {
                    onHistory()
                    onDismiss()
                }
            }
            if (onSource != null && sent) {
                Option(stringResource(R.string.message_source), { Icon(painterResource(R.drawable.ic_code), null) }) {
                    onSource()
                    onDismiss()
                }
            }
            if (event.canDelete && sent && event.sendState == SendState.Sent) {
                Option(
                    stringResource(R.string.message_delete),
                    { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                ) { confirmDelete = true }
            }
        }
    }
    if (picking) {
        EmojiPickerDialog(onDismiss = { picking = false }, packs = imagePacks, accountId = accountId) { emoji ->
            picking = false
            // Custom emoji (pictures) stay out of the quick reactions, which are text.
            if (!emoji.startsWith("mxc://")) emojiPrefs.usedReaction(emoji)
            onReact(emoji)
            onDismiss()
        }
    }
    if (confirmDelete) {
        SheetDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.message_delete_title)) },
            text = { Text(stringResource(R.string.message_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                    onDismiss()
                }) { Text(stringResource(R.string.message_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun Option(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = icon,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.combinedClickableCompat(onClick),
    )
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = combinedClickable(onClick = onClick)

/**
 * Copies a matrix.to link to the message, with servers that can find its room (from the core, as
 * Element does; if that fails, the sender's server).
 */
private fun copyMessageLink(context: Context, chat: ChatRef, event: TimelineEvent) {
    val eventId = event.eventId ?: return
    val app = context.applicationContext as EstuaryApplication
    app.appScope.launch {
        val link = try {
            app.core.get().matrixMessageLink(chat, eventId)
        } catch (_: CoreException) {
            messagePermalink(chat.id, eventId, serverOf(event.senderId))
        }
        withContext(Dispatchers.Main) {
            app.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(app.getString(R.string.message_copy_link), link))
            Toast.makeText(app, R.string.message_link_copied, Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Every emoji, to react with, in a dialog. With [packs] (Matrix), a second tab has the image
 * packs' custom emoji: picking one gives its picture's `mxc://` URL (MSC4027 reactions).
 */
@Composable
fun EmojiPickerDialog(
    onDismiss: () -> Unit,
    packs: (suspend () -> List<ImagePack>)? = null,
    accountId: String = "",
    onPicked: (String) -> Unit,
) {
    AppPopup(onDismissRequest = onDismiss) {
        Box {
            Column(Modifier.fillMaxWidth().height(480.dp)) {
                var custom by remember { mutableStateOf(false) }
                if (packs != null) {
                    androidx.compose.material3.PrimaryTabRow(
                        selectedTabIndex = if (custom) 1 else 0,
                        containerColor = Color.Transparent,
                    ) {
                        androidx.compose.material3.Tab(
                            selected = !custom,
                            onClick = { custom = false },
                            text = { Text(stringResource(R.string.composer_emoji_tab)) },
                        )
                        androidx.compose.material3.Tab(
                            selected = custom,
                            onClick = { custom = true },
                            text = { Text(stringResource(R.string.custom_emoji_tab)) },
                        )
                    }
                }
                Box(Modifier.weight(1f).padding(8.dp)) {
                    if (custom && packs != null) {
                        CustomEmojiGrid(accountId = accountId, load = packs, onPick = { onPicked(it.url) })
                    } else {
                        EmojiGrid(onPick = onPicked, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** A reaction: the emoji, or the picture of a custom one (`mxc://`), [size] tall. */
@Composable
fun ReactionKey(key: String, accountId: String, size: androidx.compose.ui.unit.TextUnit) {
    if (key.startsWith("mxc://")) {
        val height = with(androidx.compose.ui.platform.LocalDensity.current) { size.toDp() } * 1.2f
        Box(Modifier.size(height)) { CustomEmojiPicture(CustomEmoji(key, ""), accountId) }
    } else {
        Text(key, fontSize = size)
    }
}

/** Reactions under a message; tap one to add or take back yours, long-press to see who reacted. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ReactionChips(reactions: List<ReactionGroup>, accountId: String, onToggle: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(top = 2.dp),
    ) {
        reactions.forEach { reaction ->
            var showWho by remember { mutableStateOf(false) }
            Box {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (reaction.isOwn) colors.primaryContainer else colors.surfaceContainerHigh,
                    border = if (reaction.isOwn) BorderStroke(1.dp, colors.primary) else null,
                    modifier = Modifier.combinedClickable(
                        onClick = { onToggle(reaction.key) },
                        onLongClick = { showWho = true },
                    ),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        ReactionKey(reaction.key, accountId, 15.sp)
                        if (reaction.count > 1u) {
                            Text(
                                " ${reaction.count}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (reaction.isOwn) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                DropdownMenu(expanded = showWho, onDismissRequest = { showWho = false }) {
                    val openPerson = LocalOpenPerson.current
                    reaction.reactors.forEach { reactor ->
                        DropdownMenuItem(
                            leadingIcon = {
                                InitialsAvatar(reactor.name, reactor.userId, size = 36.dp, avatarUrl = reactor.avatarUrl, accountId = accountId)
                            },
                            text = { Text(reactor.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { ReactionKey(reaction.key, accountId, 18.sp) },
                            // Their profile (Message, Mention, …).
                            onClick = {
                                showWho = false
                                openPerson?.open(reactor.userId, reactor.name, reactor.avatarUrl)
                            },
                        )
                    }
                }
            }
        }
    }
}
