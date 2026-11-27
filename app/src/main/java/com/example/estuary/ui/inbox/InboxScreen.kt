package com.example.estuary.ui.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.estuary.R
import com.example.estuary.core.ChatInvite
import com.example.estuary.core.ChatPreview
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.core.Account
import com.example.estuary.core.ConnectionState
import com.example.estuary.core.EventContent
import com.example.estuary.core.MessageBody
import com.example.estuary.core.NetworkKind
import com.example.estuary.ui.common.InitialsAvatar
import com.example.estuary.ui.common.coreViewModel
import com.example.estuary.ui.common.eventContentText
import com.example.estuary.ui.common.formatChatTimestamp
import com.example.estuary.ui.common.networkName
import com.example.estuary.ui.theme.EstuaryTheme

@Composable
fun InboxScreen(
    selectedChat: ChatRef?,
    onOpenChat: (ChatSummary) -> Unit,
    onOpenSettings: () -> Unit,
    onRelinkWhatsApp: (accountId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = coreViewModel { InboxViewModel(it) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val startChat by viewModel.startChat.collectAsStateWithLifecycle()
    var showStartChat by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.openChat.collect { chat ->
            showStartChat = false
            onOpenChat(chat)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(it) }
    }

    InboxContent(
        state = state,
        selectedChat = selectedChat,
        onOpenChat = onOpenChat,
        onOpenSettings = onOpenSettings,
        onFilterChange = viewModel::setFilter,
        onNewChat = {
            viewModel.resetStartChat()
            showStartChat = true
        },
        onRespondToInvite = viewModel::respondToInvite,
        onRelinkWhatsApp = onRelinkWhatsApp,
        snackbarHostState = snackbar,
        modifier = modifier,
    )
    if (showStartChat) {
        StartChatDialog(
            state = startChat,
            accounts = state.accounts,
            onStart = viewModel::startChat,
            onDismiss = { showStartChat = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InboxContent(
    state: InboxUiState,
    selectedChat: ChatRef?,
    onOpenChat: (ChatSummary) -> Unit,
    onOpenSettings: () -> Unit,
    onFilterChange: (InboxFilter) -> Unit,
    onNewChat: () -> Unit,
    onRespondToInvite: (ChatSummary, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onRelinkWhatsApp: (accountId: String) -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onNewChat,
                icon = { Icon(Icons.Default.Create, contentDescription = null) },
                text = { Text(stringResource(R.string.new_chat)) },
            )
        },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.inbox_title)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, stringResource(R.string.settings_title))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            ConnectionBanner(
                state.connectionIssue,
                showAccount = state.accounts.size > 1,
                onRelink = onRelinkWhatsApp,
            )
            FilterRow(selected = state.filter, onSelect = onFilterChange)
            val chats = state.chats
            when {
                chats == null -> CenteredBox { CircularProgressIndicator() }
                chats.isEmpty() -> CenteredBox {
                    Text(
                        stringResource(
                            if (state.filter == InboxFilter.All) R.string.inbox_empty else R.string.inbox_empty_filtered,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    val (invites, joined) = remember(chats) { chats.partition { it.invite != null } }
                    LazyColumn(
                        // Extra room at the end so the New chat button never covers the last row.
                        contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 88.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (invites.isNotEmpty()) {
                            item(key = "header:invites") { SectionHeader(stringResource(R.string.invites_header)) }
                            items(invites, key = { "invite:${it.chat.accountId}:${it.chat.id}" }) { chat ->
                                InviteRow(
                                    chat = chat,
                                    responding = chat.chat in state.respondingInvites,
                                    onRespond = { accept -> onRespondToInvite(chat, accept) },
                                )
                            }
                            item(key = "header:chats") { SectionHeader(stringResource(R.string.inbox_title)) }
                        }
                        items(joined, key = { "${it.chat.accountId}:${it.chat.id}" }) { chat ->
                            ChatRow(
                                chat = chat,
                                selected = chat.chat == selectedChat,
                                onClick = { onOpenChat(chat) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CenteredBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun InviteRow(chat: ChatSummary, responding: Boolean, onRespond: (Boolean) -> Unit) {
    val invite = chat.invite ?: return
    val inviter = invite.inviterName ?: invite.inviterId
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        InitialsAvatar(name = chat.name, id = chat.chat.id, network = chat.chat.network)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                chat.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    chat.isDirect -> stringResource(R.string.invite_direct)
                    inviter != null -> stringResource(R.string.invite_from, inviter)
                    else -> stringResource(R.string.invite_unknown)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                if (responding) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    OutlinedButton(onClick = { onRespond(false) }) { Text(stringResource(R.string.invite_decline)) }
                    Button(onClick = { onRespond(true) }) { Text(stringResource(R.string.invite_accept)) }
                }
            }
        }
    }
}

@Composable
private fun FilterRow(selected: InboxFilter, onSelect: (InboxFilter) -> Unit) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    ) {
        items(InboxFilter.entries) { filter ->
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = {
                    Text(
                        stringResource(
                            when (filter) {
                                InboxFilter.All -> R.string.filter_all
                                InboxFilter.Matrix -> R.string.network_matrix
                                InboxFilter.WhatsApp -> R.string.network_whatsapp
                            },
                        ),
                    )
                },
            )
        }
    }
}

/**
 * Shows the connection state of [account] (the one in the worst state) unless it's connected.
 * An unlinked WhatsApp account gets a Relink action.
 */
@Composable
private fun ConnectionBanner(account: Account?, showAccount: Boolean, onRelink: (String) -> Unit) {
    val connection = account?.connection
    val status = when (connection) {
        null, ConnectionState.Connected -> return
        ConnectionState.Connecting -> stringResource(R.string.connection_connecting)
        ConnectionState.Offline -> stringResource(R.string.connection_offline)
        is ConnectionState.SignedOut -> stringResource(R.string.connection_signed_out)
        is ConnectionState.Error -> stringResource(R.string.connection_error, connection.message)
    }
    val relink = account.network == NetworkKind.WHATS_APP && connection is ConnectionState.SignedOut
    val text = if (showAccount) {
        stringResource(R.string.connection_of_account, networkName(account.network), account.userId, status)
    } else {
        status
    }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (relink) {
                TextButton(onClick = { onRelink(account.id) }, modifier = Modifier.padding(end = 8.dp)) {
                    Text(stringResource(R.string.settings_relink))
                }
            }
        }
    }
}

@Composable
private fun ChatRow(chat: ChatSummary, selected: Boolean, onClick: () -> Unit) {
    val unread = chat.unreadCount > 0u || chat.isMarkedUnread
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        InitialsAvatar(name = chat.name, id = chat.chat.id, network = chat.chat.network)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                chat.lastActivityMs?.let { ms ->
                    val time = remember(ms) { formatChatTimestamp(ms) }
                    Text(
                        time,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.preview?.let { previewText(it, chat.isDirect) }.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                UnreadBadge(chat)
            }
        }
    }
}

@Composable
private fun previewText(preview: ChatPreview, isDirect: Boolean): String {
    val text = eventContentText(preview.content)
    if (preview.content is EventContent.State) return text
    return when {
        preview.isOwn -> stringResource(R.string.preview_own, text)
        !isDirect && preview.senderName != null -> stringResource(R.string.preview_sender, preview.senderName, text)
        else -> text
    }
}

@Composable
private fun UnreadBadge(chat: ChatSummary) {
    val count = chat.unreadCount.toInt()
    when {
        chat.mentionCount > 0u -> Badge(
            containerColor = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 8.dp),
        ) { Text("@$count") }
        count > 0 -> Badge(
            containerColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp),
        ) { Text(if (count > 999) "999+" else count.toString()) }
        chat.isMarkedUnread -> Badge(
            containerColor = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp).size(10.dp),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun InboxPreview() {
    val now = System.currentTimeMillis().toULong()
    fun chat(id: String, name: String, text: String, unread: UInt, direct: Boolean) = ChatSummary(
        chat = ChatRef("preview", NetworkKind.MATRIX, id),
        name = name,
        avatarUrl = null,
        isDirect = direct,
        lastActivityMs = now - 60_000u,
        unreadCount = unread,
        mentionCount = 0u,
        isMarkedUnread = false,
        preview = ChatPreview(
            senderName = "Alice",
            isOwn = false,
            content = EventContent.Message(MessageBody.Text(text)),
        ),
        invite = null,
    )
    EstuaryTheme {
        InboxContent(
            state = InboxUiState(
                chats = listOf(
                    chat("!i", "Weekend plans", "", 0u, false)
                        .copy(invite = ChatInvite(inviterId = "@bob:example.org", inviterName = "Bob"), preview = null),
                    chat("!a", "Alice", "See you tomorrow!", 2u, true),
                    chat("!b", "Rust Android", "UniFFI 0.33 is out", 0u, false),
                ),
            ),
            selectedChat = null,
            onOpenChat = {},
            onOpenSettings = {},
            onFilterChange = {},
            onNewChat = {},
            onRespondToInvite = { _, _ -> },
        )
    }
}
