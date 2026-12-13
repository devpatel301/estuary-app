package chat.estuary.ui.timeline

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.rememberLazyListState
import chat.estuary.platform.localDateTimeText
import chat.estuary.app.AppServices
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.platform.toast
import chat.estuary.app.LocalApp
import chat.estuary.platform.Platform
import chat.estuary.resources.*
import chat.estuary.ui.common.AppPopup
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.mediaLabel
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreException
import chat.estuary.core.EditVersion
import chat.estuary.core.EventContent
import chat.estuary.core.ForwardSource
import chat.estuary.core.InboxQuery
import chat.estuary.core.MediaUpload
import chat.estuary.core.Member
import chat.estuary.core.NetworkKind
import chat.estuary.core.Mention
import chat.estuary.core.MessageBody
import chat.estuary.core.PinnedMessage
import chat.estuary.core.ThreadInfo
import chat.estuary.core.TimelineEvent
import chat.estuary.core.inboxFlow
import chat.estuary.core.userMessage
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.messageBodyText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// ---------------------------------------------------------------------------------------------
// Drafts
// ---------------------------------------------------------------------------------------------

// ---------------------------------------------------------------------------------------------
// Threads, pins
// ---------------------------------------------------------------------------------------------

/** "3 replies · Alice: latest" under a thread's first message; opens the thread. */
@Composable
fun ThreadChip(thread: ThreadInfo, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainer,
        onClick = onClick,
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Icon(painterResource(Res.drawable.ic_thread), null, tint = colors.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                pluralStringResource(Res.plurals.thread_replies, thread.replies.toInt(), thread.replies.toInt()),
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
            )
            val latest = listOfNotNull(thread.latestSender, thread.latestText).joinToString(": ")
            if (latest.isNotEmpty()) {
                Text(
                    " · $latest",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The latest pinned message above the timeline; tap jumps to it (then the one before), the pin icon lists them all. */
@Composable
fun PinnedBar(pinned: List<PinnedMessage>, onJump: (String) -> Unit, onShowAll: () -> Unit) {
    if (pinned.isEmpty()) return
    var index by remember(pinned.size) { mutableStateOf(pinned.lastIndex) }
    val shown = pinned.getOrNull(index) ?: pinned.last()
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    onJump(shown.eventId)
                    index = if (index > 0) index - 1 else pinned.lastIndex
                }
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (pinned.size > 1) stringResource(Res.string.pinned_count, index + 1, pinned.size) else stringResource(Res.string.pinned_one),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                )
                Text(
                    pinnedText(shown),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onShowAll) {
                Icon(painterResource(Res.drawable.ic_pin), stringResource(Res.string.pinned_all))
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun pinnedText(pinned: PinnedMessage): String {
    val body = pinned.body?.let { messageBodyText(it) } ?: stringResource(Res.string.pinned_unavailable)
    return pinned.senderName?.let { "$it: $body" } ?: body
}

@Composable
fun PinnedListDialog(pinned: List<PinnedMessage>, onJump: (String) -> Unit, onUnpin: (String) -> Unit, onDismiss: () -> Unit) {
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.pinned_all)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(pinned.asReversed(), key = { it.eventId }) { p ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            pinnedText(p),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    onDismiss()
                                    onJump(p.eventId)
                                }
                                .padding(vertical = 10.dp),
                        )
                        TextButton(onClick = { onUnpin(p.eventId) }) { Text(stringResource(Res.string.message_unpin)) }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_close)) } },
    )
}

// ---------------------------------------------------------------------------------------------
// Edit history, source
// ---------------------------------------------------------------------------------------------

@Composable
fun EditHistoryDialog(versions: List<EditVersion>, onDismiss: () -> Unit) {
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.message_history)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                items(versions.asReversed()) { version ->
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Text(
                            remember(version.timestampMs) { formatDateTime(version.timestampMs) },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(messageBodyText(version.body), style = MaterialTheme.typography.bodyLarge)
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_close)) } },
    )
}

private fun formatDateTime(ms: ULong): String = localDateTimeText(ms.toLong())

@Composable
fun SourceDialog(source: String, onDismiss: () -> Unit) {
    val platform = LocalApp.current.platform
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.message_source)) },
        text = {
            Box(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
                Text(source, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_close)) } },
        dismissButton = {
            TextButton(onClick = {
                platform.copyText(source, "source")
                platform.toast(Res.string.message_copied)
            }) { Text(stringResource(Res.string.message_copy)) }
        },
    )
}

// ---------------------------------------------------------------------------------------------
// Mentions
// ---------------------------------------------------------------------------------------------

/** The "@word" being typed at the end of the text, if any (without the "@"). */
fun mentionQuery(text: String): String? {
    val at = text.lastIndexOf('@')
    if (at < 0) return null
    if (at > 0 && !text[at - 1].isWhitespace()) return null
    val query = text.substring(at + 1)
    return query.takeIf { it.length <= 32 && it.none { c -> c == '\n' } && query.count { it == ' ' } <= 1 }
}

/**
 * The mention of everyone in a group chat that matches the "@…" being typed: Matrix "@room",
 * WhatsApp "@all" (it notifies everyone who hasn't muted it). `null` in direct chats or when it
 * doesn't match.
 */
fun everyoneMention(query: String, whatsApp: Boolean, isDirect: Boolean): Mention? {
    if (isDirect) return null
    val word = if (whatsApp) "all" else "room"
    val typed = query.lowercase()
    val matches = word.startsWith(typed) || (typed.isNotEmpty() && "everyone".startsWith(typed))
    return if (matches) Mention("@$word", "@$word") else null
}

/**
 * WhatsApp groups: people from the contacts who aren't in the group, suggested for "@" after the
 * members (as WhatsApp does); a group admin can add them.
 */
class OutsiderMentions(
    /** Contacts matching the query, but not [members] (who are in the group). */
    val search: suspend (query: String, members: List<Member>) -> List<Member>,
    /** Whether the user may add people (a group admin). */
    val canAdd: Boolean,
    /** Adds someone to the group; `true` once done. */
    val add: suspend (Member) -> Boolean,
)

/** [OutsiderMentions] for a WhatsApp group (`null` elsewhere): the account's contacts. */
@Composable
fun rememberOutsiderMentions(chat: ChatRef, isDirect: Boolean, viewModel: TimelineViewModel): OutsiderMentions? {
    if (chat.network != NetworkKind.WHATS_APP || isDirect) return null
    val app = LocalApp.current
    // Whether the user may add people (an admin, or everyone may): asked once per chat.
    val canAdd by produceState(false, chat) {
        value = try {
            app.core.get().chatDetails(chat).can.invite
        } catch (_: CoreException) {
            false
        }
    }
    return remember(chat, canAdd) {
        OutsiderMentions(
            search = { query, members ->
                val inGroup = members.flatMap { listOfNotNull(it.userId, it.avatarUrl) }.map(::numberOf).toSet()
                try {
                    app.core.get().searchPeople(query)
                        .filter { it.accountId == chat.accountId && it.network == NetworkKind.WHATS_APP }
                        .mapNotNull { person ->
                            // The contact's phone-number JID (what WhatsApp's people search puts there).
                            val jid = person.avatarUrl?.takeIf { '@' in it } ?: return@mapNotNull null
                            if (numberOf(jid) in inGroup) null else Member(jid, person.displayName ?: person.address, jid)
                        }
                } catch (_: CoreException) {
                    emptyList()
                }
            },
            canAdd = canAdd,
            add = { person ->
                try {
                    app.core.get().invite(chat, listOf(person.userId))
                    true
                } catch (e: CoreException) {
                    viewModel.notice(e.userMessage())
                    false
                }
            },
        )
    }
}

/** The user part (number) of a WhatsApp JID. */
private fun numberOf(jid: String) = jid.substringBefore('@').substringBefore(':')

/**
 * People matching the "@…" being typed, above the composer; [everyone] first if it matches, and
 * [outsiders] (not in the group) last, marked so, enabled only if [canAddOutsiders].
 */
@Composable
fun MentionSuggestions(
    members: List<Member>,
    accountId: String,
    onPick: (Member) -> Unit,
    everyone: Mention? = null,
    onPickEveryone: (Mention) -> Unit = {},
    outsiders: List<Member> = emptyList(),
    canAddOutsiders: Boolean = false,
    onPickOutsider: (Member) -> Unit = {},
    /** The row the keyboard is on: [everyone], then [members], then [outsiders]. */
    highlighted: Int? = null,
) {
    if (members.isEmpty() && everyone == null && outsiders.isEmpty()) return
    val first = if (everyone != null) 1 else 0
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        val list = rememberLazyListState()
        LaunchedEffect(highlighted) { highlighted?.let { list.animateScrollToItem(it) } }
        LazyColumn(Modifier.heightIn(max = 220.dp), state = list) {
            if (everyone != null) {
                item(key = "everyone") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().highlighted(highlighted == 0).clickable { onPickEveryone(everyone) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        InitialsAvatar(everyone.text.removePrefix("@"), everyone.userId, size = 32.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(everyone.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                            Text(
                                stringResource(Res.string.mention_everyone),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            items(members.size, key = { members[it].userId }) { i ->
                val member = members[i]
                MentionRow(member, member.userId, accountId, enabled = true, highlighted = highlighted == first + i) { onPick(member) }
            }
            items(outsiders.size, key = { "outsider:" + outsiders[it].userId }) { i ->
                val person = outsiders[i]
                val note = stringResource(if (canAddOutsiders) Res.string.mention_not_in_group_admin else Res.string.mention_not_in_group)
                MentionRow(person, note, accountId, enabled = canAddOutsiders, highlighted = highlighted == first + members.size + i) {
                    onPickOutsider(person)
                }
            }
        }
    }
}

@Composable
private fun MentionRow(
    member: Member,
    detail: String,
    accountId: String,
    enabled: Boolean,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .highlighted(highlighted)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        InitialsAvatar(member.name, member.userId, size = 32.dp, avatarUrl = member.avatarUrl, accountId = accountId)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(member.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Selection and forwarding
// ---------------------------------------------------------------------------------------------

/** The top bar while messages are selected. */
@Composable
fun SelectionBar(
    count: Int,
    /** Every selected message can be deleted for everyone. */
    canDelete: Boolean,
    onClose: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit,
    onDelete: (forEveryone: Boolean) -> Unit,
    /** All selected messages are starred: the star button unstars them. */
    allStarred: Boolean = false,
    onStar: (() -> Unit)? = null,
) {
    var choosing by remember { mutableStateOf(false) }
    if (choosing) {
        SheetDialog(
            onDismissRequest = { choosing = false },
            title = { Text(pluralStringResource(Res.plurals.selection_delete_title, count, count)) },
            text = {
                Text(
                    stringResource(if (canDelete) Res.string.selection_delete_text else Res.string.selection_delete_text_mine),
                )
            },
            dismissButton = {
                TextButton(onClick = {
                    choosing = false
                    onDelete(false)
                }) { Text(stringResource(Res.string.message_delete_for_me)) }
            },
            confirmButton = {
                if (canDelete) {
                    TextButton(onClick = {
                        choosing = false
                        onDelete(true)
                    }) { Text(stringResource(Res.string.selection_delete_everyone), color = MaterialTheme.colorScheme.error) }
                }
            },
        )
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, stringResource(Res.string.action_cancel)) }
            Text(
                pluralStringResource(Res.plurals.selected_count, count, count),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCopy) { Icon(painterResource(Res.drawable.ic_copy), stringResource(Res.string.message_copy)) }
            IconButton(onClick = onForward) { Icon(painterResource(Res.drawable.ic_forward), stringResource(Res.string.message_forward)) }
            if (onStar != null) {
                IconButton(onClick = onStar) {
                    Icon(Icons.Default.Star, stringResource(if (allStarred) Res.string.message_unstar else Res.string.message_star))
                }
            }
            IconButton(onClick = { choosing = true }) { Icon(Icons.Default.Delete, stringResource(Res.string.message_delete)) }
        }
    }
}

/** Copies the texts of [events] (oldest first), one per line. */
fun copyMessages(platform: Platform, events: List<TimelineEvent>) {
    val text = events.mapNotNull { it.plainText() }.joinToString("\n")
    platform.copyText(text, "messages")
    platform.toast(Res.string.message_copied)
}

/**
 * Pick chats (any account) to forward [events] to, and which copies say "Forwarded": other
 * people's messages by default (the last choice is remembered in the `markForwarded`
 * preference), not your own; with several messages, each can be chosen.
 */
@Composable
fun ForwardDialog(
    events: List<TimelineEvent>,
    onDismiss: () -> Unit,
    onForward: (targets: List<ChatSummary>, marked: List<Boolean>) -> Unit,
) {
    val app = LocalApp.current
    val fromOthers = remember(events) { events.any { !it.isOwn } }
    // Switched on, it marks other people's messages; with only your own, those.
    fun defaults(on: Boolean) = events.map { on && (!it.isOwn || !fromOthers) }
    val marked = remember(events) {
        androidx.compose.runtime.mutableStateListOf<Boolean>().apply {
            addAll(defaults(fromOthers && app.prefs.current.markForwarded))
        }
    }
    var choosing by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val chosen = remember { androidx.compose.runtime.mutableStateListOf<ChatSummary>() }
    val chatsFlow = remember(query) {
        kotlinx.coroutines.flow.flow {
            emitAll(app.core.get().inboxFlow(InboxQuery(name = query.ifBlank { null }), 60))
        }
    }
    val page by chatsFlow.collectAsStateWithLifecycle(initialValue = null)
    AppPopup(onDismissRequest = onDismiss) {
        Box(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(Res.string.forward_title), style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(Res.string.forward_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
                LazyColumn(Modifier.heightIn(max = if (choosing) 220.dp else 400.dp)) {
                    items(page?.chats.orEmpty().filter { it.invite == null }, key = { "${it.chat.accountId}/${it.chat.id}" }) { chat ->
                        val selected = chosen.any { it.chat == chat.chat }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { if (selected) chosen.removeAll { it.chat == chat.chat } else chosen.add(chat) }
                                .padding(vertical = 6.dp),
                        ) {
                            Checkbox(checked = selected, onCheckedChange = null)
                            InitialsAvatar(
                                chat.name,
                                chat.chat.id,
                                size = 36.dp,
                                network = chat.chat.network,
                                avatarUrl = chat.avatarUrl,
                                accountId = chat.chat.accountId,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(chat.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            val on = !marked.any { it }
                            defaults(on).forEachIndexed { i, mark -> marked[i] = mark }
                        }
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        stringResource(Res.string.forward_mark),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = marked.any { it },
                        onCheckedChange = { on -> defaults(on).forEachIndexed { i, mark -> marked[i] = mark } },
                    )
                }
                if (events.size > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(Res.string.forward_marked_count, marked.count { it }, events.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { choosing = !choosing }) {
                            Text(stringResource(if (choosing) Res.string.forward_choose_hide else Res.string.forward_choose))
                        }
                    }
                    if (choosing) {
                        LazyColumn(Modifier.heightIn(max = 220.dp)) {
                            itemsIndexed(events) { i, event ->
                                val body = (event.content as? EventContent.Message)?.body
                                val preview = event.plainText()
                                    ?: (body as? MessageBody.Media)?.let { mediaLabel(it.kind) }
                                    ?: ""
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { marked[i] = !marked[i] }
                                        .padding(vertical = 2.dp),
                                ) {
                                    Checkbox(checked = marked[i], onCheckedChange = null)
                                    Column(Modifier.weight(1f)) {
                                        val sender = if (event.isOwn) stringResource(Res.string.timeline_you) else event.senderName
                                        if (!sender.isNullOrBlank()) {
                                            Text(
                                                sender,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(preview, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
                    FilledIconButton(
                        onClick = {
                            // Remembered for next time: whether other people's messages were marked.
                            if (fromOthers) {
                                val others = events.indices.any { marked[it] && !events[it].isOwn }
                                if (app.prefs.current.markForwarded != others) {
                                    app.prefs.update { it.copy(markForwarded = others) }
                                }
                            }
                            onForward(chosen.toList(), marked.toList())
                        },
                        enabled = chosen.isNotEmpty(),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, stringResource(Res.string.message_forward))
                    }
                }
            }
        }
    }
}

/**
 * Forwards [events] from [from] to [targets], in the app's scope: texts as new messages (with
 * their formatting), files downloaded and sent again (so it works across accounts and networks).
 * Polls and other kinds are skipped. [marked] (one per event): that copy says "Forwarded" (on
 * Matrix also where it came from, when the original is a Matrix message).
 */
fun forwardMessages(
    app: AppServices,
    from: ChatRef,
    events: List<TimelineEvent>,
    targets: List<ChatSummary>,
    marked: List<Boolean>,
) {
    app.appScope.launch {
        val core = app.core.get()
        for (target in targets) {
            val timeline = try {
                core.openTimeline(target.chat)
            } catch (e: CoreException) {
                toast(app, e.userMessage())
                continue
            }
            try {
                for ((i, event) in events.withIndex()) {
                    val markForwarded = marked.getOrElse(i) { false }
                    val source = event.eventId?.let { ForwardSource(chat = from, eventId = it) }
                    when (val body = (event.content as? EventContent.Message)?.body) {
                        is MessageBody.Text -> timeline.forwardText(body.text, body.html, markForwarded, source)
                        is MessageBody.Notice -> timeline.forwardText(body.text, body.html, markForwarded, source)
                        is MessageBody.Emote -> timeline.forwardText(body.text, body.html, markForwarded, source)
                        is MessageBody.Media -> {
                            val media = body.media ?: continue
                            val path = core.loadMedia(from.accountId, media.source)
                            timeline.sendMedia(
                                MediaUpload(
                                    path = path,
                                    filename = media.filename ?: "file",
                                    mimetype = media.mimetype ?: "application/octet-stream",
                                    kind = body.kind,
                                    caption = body.caption.ifBlank { null },
                                    width = media.width,
                                    height = media.height,
                                    durationMs = media.durationMs,
                                    isVoice = media.isVoice,
                                    waveform = media.waveform,
                                    forwarded = markForwarded,
                                    forwardSource = source,
                                ),
                            )
                        }
                        else -> Unit
                    }
                }
            } catch (e: CoreException) {
                toast(app, e.userMessage())
            } finally {
                timeline.close()
            }
        }
        app.platform.toast(Res.string.forward_done)
    }
}

private suspend fun toast(app: AppServices, message: String) = withContext(Dispatchers.Main) {
    app.platform.toast(message)
}
