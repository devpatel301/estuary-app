package chat.estuary.ui.chatinfo

import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.settings.RoomPackPopup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import chat.estuary.EstuaryApplication
import chat.estuary.notifications.BubbleResult
import chat.estuary.notifications.ChatTarget
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.R
import chat.estuary.core.ChatChange
import chat.estuary.core.ChatDetails
import chat.estuary.core.ChatRef
import chat.estuary.core.MemberState
import chat.estuary.core.NetworkKind
import chat.estuary.core.NotificationLevel
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.matrix.LeaveSpaceDialog
import chat.estuary.ui.matrix.PeerVerificationRow
import kotlinx.coroutines.launch

/** What the chat info screen can open. */
interface ChatInfoNavigation {
    fun members(chat: ChatRef)
    fun permissions(chat: ChatRef)
    fun access(chat: ChatRef)
    fun invite(chat: ChatRef)
    /** A space's (community's) rooms. */
    fun rooms(chat: ChatRef) {}
    /** A new room (group) in a space (community). */
    fun createIn(chat: ChatRef) {}
    /** Media, links and docs. */
    fun gallery(chat: ChatRef) {}
    /** The chat's downloaded files, to clear them. */
    fun storage(chat: ChatRef, title: String) {}
    fun starred(chat: ChatRef) {}
    /** Matrix: the room's threads. */
    fun threads(chat: ChatRef) {}
    /** Matrix: verify [userId], the other person of a direct chat. */
    fun verifyUser(accountId: String, userId: String, name: String) {}
    fun back()
    /** After leaving: back to the chat list. */
    fun left()
    /** The chat now floats as a bubble: close it here too. */
    fun bubbled() = left()
}

@Composable
fun chatInfoViewModel(chat: ChatRef) = coreViewModel(key = "chatinfo:${chat.accountId}:${chat.id}") { ChatInfoViewModel(it, chat) }

/**
 * Chat info, one layout for both networks (WhatsApp's group info and Element X's room details):
 * picture, name and description; quick actions; notifications; people; settings (only what the
 * user's role allows); and at the bottom block / report / leave.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatInfoScreen(chat: ChatRef, nav: ChatInfoNavigation, modifier: Modifier = Modifier) {
    val viewModel = chatInfoViewModel(chat)
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(state.left) { if (state.left) nav.left() }
    val details = state.details
    var editing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf<Choice?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var showPack by remember { mutableStateOf(false) }
    if (showPack) RoomPackPopup(chat) { showPack = false }
    var exporting by remember { mutableStateOf(false) }
    if (exporting) state.details?.let { ExportChatSheet(chat, it.name) { exporting = false } }
    var leavingSpace by remember { mutableStateOf(false) }
    val bubbleHint = stringResource(R.string.bubble_needs_approval)
    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.changeAvatar(context, uri)
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = nav::back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) } },
                title = {
                    Text(
                        stringResource(
                            when {
                                details == null -> R.string.ci_title
                                details.isSpace && chat.network == NetworkKind.WHATS_APP -> R.string.ci_title_community
                                details.isSpace -> R.string.ci_title_space
                                details.isDirect -> R.string.ci_title_contact
                                else -> R.string.ci_title_group
                            },
                        ),
                    )
                },
                actions = {
                    if (details != null && (details.can.rename || details.can.changeTopic)) {
                        IconButton(onClick = { editing = true }) { Icon(Icons.Default.Edit, stringResource(R.string.ci_edit)) }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (details == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (state.error != null) Text(state.error!!, textAlign = TextAlign.Center) else CircularProgressIndicator()
            }
            return@Scaffold
        }
        val whatsApp = chat.network == NetworkKind.WHATS_APP
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.padding(padding)) {
            item {
                Header(
                    details,
                    onChangeAvatar = if (details.can.changeAvatar) {
                        { pickAvatar.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    } else {
                        null
                    },
                    onEditTopic = if (details.can.changeTopic && !details.isDirect) {
                        { editing = true }
                    } else {
                        null
                    },
                )
            }
            item {
                QuickActions(
                    details = details,
                    onMute = {
                        val muted = details.notifications == NotificationLevel.MUTE
                        viewModel.change(ChatChange.Notifications(if (muted) NotificationLevel.ALL else NotificationLevel.MUTE))
                    },
                    onInvite = { nav.invite(chat) },
                    onShare = {
                        scope.launch {
                            viewModel.inviteLink(false)?.let { link ->
                                context.startActivity(
                                    Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null),
                                )
                            }
                        }
                    },
                )
            }
            if (!details.isSpace) {
                item {
                    Card(stringResource(R.string.ci_section_notifications)) {
                        InfoRow(
                            Icons.Default.Notifications,
                            stringResource(R.string.ci_notifications),
                            notificationLabel(details.notifications),
                        ) { choosing = Choice.Notifications }
                        // The chat as a floating bubble (Android conversation bubbles).
                        InfoRow(
                            painterIcon = R.drawable.ic_open_bubble,
                            title = stringResource(R.string.timeline_open_bubble),
                            subtitle = stringResource(R.string.ci_bubble_hint),
                        ) {
                            scope.launch {
                                val app = context.applicationContext as EstuaryApplication
                                val target = ChatTarget(chat, details.name, details.isDirect)
                                val icon = app.notifier.icons.icon(chat.accountId, details.avatarUrl)
                                when (app.notifier.openBubble(target, emptyList(), icon)) {
                                    BubbleResult.Shown -> nav.bubbled()
                                    BubbleResult.NeedsConversationApproval -> snackbar.showSnackbar(bubbleHint)
                                    BubbleResult.Blocked -> context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            val peer = details.peerId
            if (details.isDirect && !whatsApp && peer != null) {
                item {
                    Card(null) {
                        PeerVerificationRow(chat.accountId, peer) { nav.verifyUser(chat.accountId, peer, details.name) }
                    }
                }
            }
            if (details.isSpace) {
                item {
                    Card(stringResource(if (whatsApp) R.string.space_groups else R.string.space_rooms)) {
                        InfoRow(
                            Icons.AutoMirrored.Filled.List,
                            stringResource(if (whatsApp) R.string.space_manage_groups else R.string.space_manage_rooms),
                        ) { nav.rooms(chat) }
                        if (details.can.manageRooms) {
                            InfoRow(Icons.Default.Add, stringResource(if (whatsApp) R.string.space_new_group else R.string.space_new_room)) {
                                nav.createIn(chat)
                            }
                        }
                    }
                }
            }
            if (!details.isDirect) {
                item {
                    Card(stringResource(R.string.ci_section_people)) {
                        val requests = state.members.orEmpty().count { it.state == MemberState.REQUESTED }
                        InfoRow(
                            Icons.Default.Person,
                            pluralStringResource(R.plurals.ci_members, details.memberCount.toInt(), details.memberCount.toInt()),
                            if (requests > 0) pluralStringResource(R.plurals.ci_requests, requests, requests) else null,
                        ) { nav.members(chat) }
                        if (details.can.invite) {
                            InfoRow(Icons.Default.Add, stringResource(R.string.ci_add_people)) { nav.invite(chat) }
                        }
                        if (!whatsApp || details.can.changeGroupSettings || details.can.invite) {
                            InfoRow(Icons.Default.Share, stringResource(R.string.ci_invite_link)) {
                                scope.launch {
                                    viewModel.inviteLink(false)?.let { link ->
                                        context.getSystemService(ClipboardManager::class.java)
                                            ?.setPrimaryClip(ClipData.newPlainText("link", link))
                                        Toast.makeText(context, context.getString(R.string.ci_link_copied, link), Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }
                        if (whatsApp && details.can.changeGroupSettings) {
                            InfoRow(Icons.Default.Warning, stringResource(R.string.ci_reset_link), stringResource(R.string.ci_reset_link_hint)) {
                                confirm = Confirm.ResetLink
                            }
                        }
                    }
                }
            }
            if (!details.isSpace) {
                item {
                    Card(null) {
                        InfoRow(painterIcon = R.drawable.ic_image, title = stringResource(R.string.gallery_title)) { nav.gallery(chat) }
                        InfoRow(painterIcon = R.drawable.ic_storage, title = stringResource(R.string.storage_chat_row)) { nav.storage(chat, details.name) }
                        InfoRow(painterIcon = R.drawable.ic_file, title = stringResource(R.string.export_title)) { exporting = true }
                        InfoRow(Icons.Default.Star, stringResource(R.string.starred_title)) { nav.starred(chat) }
                        if (!whatsApp && !details.isDirect) {
                            InfoRow(painterIcon = R.drawable.ic_thread, title = stringResource(R.string.threads_title)) { nav.threads(chat) }
                        }
                        if (!whatsApp) {
                            // The room's custom emoji and stickers: use them everywhere, or add to them.
                            InfoRow(painterIcon = R.drawable.ic_sticker, title = stringResource(R.string.packs_room)) { showPack = true }
                        }
                    }
                }
            }
            if (!details.isDirect) {
                item {
                    if (whatsApp) {
                        // The admins' switches have a screen of their own (as on WhatsApp).
                        Card(stringResource(R.string.ci_section_group_settings)) {
                            InfoRow(Icons.Default.Lock, stringResource(R.string.ci_group_permissions), stringResource(R.string.ci_group_permissions_hint)) {
                                nav.permissions(chat)
                            }
                            if (!details.isSpace) {
                                InfoRow(
                                    painterIcon = R.drawable.ic_history,
                                    title = stringResource(R.string.ci_disappearing),
                                    subtitle = disappearingLabel(details.disappearingSeconds ?: 0u),
                                    enabled = details.can.changeGroupSettings && !state.busy,
                                    onClick = { choosing = Choice.Disappearing },
                                )
                            }
                        }
                    } else {
                        Card(stringResource(R.string.ci_section_settings)) {
                            InfoRow(Icons.Default.Lock, stringResource(R.string.ci_permissions), stringResource(R.string.ci_permissions_hint)) { nav.permissions(chat) }
                            InfoRow(Icons.Default.Share, stringResource(R.string.ci_access), stringResource(R.string.ci_access_hint)) { nav.access(chat) }
                            if (!details.isSpace) {
                                InfoRow(
                                    Icons.Default.Lock,
                                    stringResource(R.string.ci_encryption),
                                    stringResource(if (details.isEncrypted) R.string.ci_encryption_on else R.string.ci_encryption_off),
                                ) { if (!details.isEncrypted && details.can.enableEncryption) confirm = Confirm.Encrypt }
                            }
                        }
                    }
                }
            } else if (!whatsApp) {
                item {
                    Card(stringResource(R.string.ci_section_settings)) {
                        InfoRow(
                            Icons.Default.Lock,
                            stringResource(R.string.ci_encryption),
                            stringResource(if (details.isEncrypted) R.string.ci_encryption_on else R.string.ci_encryption_off),
                        ) { if (!details.isEncrypted && details.can.enableEncryption) confirm = Confirm.Encrypt }
                    }
                }
            }
            // A WhatsApp one-to-one chat's own disappearing-messages timer (groups have it above).
            if (whatsApp && details.isDirect) {
                item {
                    Card(null) {
                        InfoRow(
                            painterIcon = R.drawable.ic_history,
                            title = stringResource(R.string.ci_disappearing),
                            subtitle = disappearingLabel(details.disappearingSeconds ?: 0u),
                            enabled = !state.busy,
                            onClick = { choosing = Choice.Disappearing },
                        )
                    }
                }
            }
            item {
                Card(null) {
                    val peer = details.peerId
                    if (peer != null) {
                        val blocked = details.peerBlocked == true
                        InfoRow(Icons.Default.Warning, stringResource(if (blocked) R.string.ci_unblock else R.string.ci_block), danger = !blocked) {
                            if (blocked) viewModel.block(peer, false) else confirm = Confirm.Block
                        }
                    }
                    if (!whatsApp) {
                        InfoRow(Icons.Default.Warning, stringResource(R.string.ci_report), danger = true) { confirm = Confirm.Report }
                    }
                    if (!details.isDirect || !whatsApp) {
                        val leave = when {
                            !details.isSpace -> R.string.ci_leave
                            whatsApp -> R.string.space_leave_community
                            else -> R.string.space_leave
                        }
                        InfoRow(Icons.Default.Star, stringResource(leave), danger = true) {
                            // A Matrix space can be left with the rooms in it.
                            if (details.isSpace && !whatsApp) leavingSpace = true else confirm = Confirm.Leave
                        }
                    }
                }
            }
        }
    }

    // Dialogs.
    if (leavingSpace && details != null) {
        LeaveSpaceDialog(chat, details.name, onDismiss = { leavingSpace = false }) {
            leavingSpace = false
            nav.left()
        }
    }
    if (editing && details != null) {
        EditDialog(details, onDismiss = { editing = false }) { name, topic ->
            editing = false
            if (name != details.name && details.can.rename) viewModel.change(ChatChange.Name(name))
            if (topic != details.topic.orEmpty() && details.can.changeTopic) viewModel.change(ChatChange.Topic(topic))
        }
    }
    when (choosing) {
        Choice.Notifications -> details?.let { d ->
            val levels = buildList {
                add(NotificationLevel.ALL)
                if (chat.network == NetworkKind.MATRIX) add(NotificationLevel.MENTIONS_AND_KEYWORDS)
                add(NotificationLevel.MUTE)
            }
            ChoiceDialog(
                title = stringResource(R.string.ci_notifications),
                options = levels.map { notificationLabel(it) },
                selected = levels.indexOf(d.notifications),
                onDismiss = { choosing = null },
            ) { i ->
                choosing = null
                viewModel.change(ChatChange.Notifications(levels[i]))
            }
        }
        Choice.Disappearing -> details?.let { d ->
            val values = listOf(0u, 86_400u, 604_800u, 7_776_000u)
            ChoiceDialog(
                title = stringResource(R.string.ci_disappearing),
                options = listOf(
                    stringResource(R.string.ci_disappearing_off),
                    stringResource(R.string.ci_disappearing_24h),
                    stringResource(R.string.ci_disappearing_7d),
                    stringResource(R.string.ci_disappearing_90d),
                ),
                selected = values.indexOf(d.disappearingSeconds ?: 0u),
                onDismiss = { choosing = null },
            ) { i ->
                choosing = null
                viewModel.change(ChatChange.Disappearing(values[i]))
            }
        }
        null -> Unit
    }
    confirm?.let { what ->
        var reason by remember { mutableStateOf("") }
        SheetDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(what.title)) },
            text = {
                Column {
                    Text(stringResource(what.text))
                    if (what == Confirm.Report) {
                        OutlinedTextField(
                            value = reason,
                            onValueChange = { reason = it },
                            label = { Text(stringResource(R.string.ci_report_reason)) },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when (what) {
                        Confirm.Leave -> viewModel.leave()
                        Confirm.Block -> details?.peerId?.let { viewModel.block(it, true) }
                        Confirm.Report -> viewModel.report(reason, context.getString(R.string.ci_reported))
                        Confirm.Encrypt -> viewModel.change(ChatChange.EnableEncryption)
                        Confirm.ResetLink -> scope.launch { viewModel.inviteLink(true) }
                    }
                }) { Text(stringResource(what.action), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private enum class Choice { Notifications, Disappearing }

private enum class Confirm(val title: Int, val text: Int, val action: Int) {
    Leave(R.string.ci_leave_title, R.string.ci_leave_text, R.string.ci_leave),
    Block(R.string.ci_block_title, R.string.ci_block_text, R.string.ci_block),
    Report(R.string.ci_report_title, R.string.ci_report_text, R.string.ci_report),
    Encrypt(R.string.ci_encrypt_title, R.string.ci_encrypt_text, R.string.ci_encrypt),
    ResetLink(R.string.ci_reset_link, R.string.ci_reset_link_text, R.string.ci_reset_link),
}

@Composable
private fun Header(details: ChatDetails, onChangeAvatar: (() -> Unit)?, onEditTopic: (() -> Unit)? = null) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Box(Modifier.clip(RoundedCornerShape(50)).let { if (onChangeAvatar != null) it.clickable(onClick = onChangeAvatar) else it }) {
            InitialsAvatar(
                details.name,
                details.chat.id,
                size = 104.dp,
                network = details.chat.network,
                avatarUrl = details.avatarUrl,
                accountId = details.chat.accountId,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(details.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        val subtitle = when {
            details.isDirect -> details.peerId
            else -> pluralStringResource(R.plurals.ci_members, details.memberCount.toInt(), details.memberCount.toInt())
        }
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        details.canonicalAlias?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        details.peerUsername?.let {
            Text("@$it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        details.topic?.let { topic ->
            var expanded by remember { mutableStateOf(false) }
            Text(
                topic,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp).clickable { expanded = !expanded },
            )
        }
        if (details.topic == null && onEditTopic != null) {
            TextButton(onClick = onEditTopic, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(if (details.chat.network == NetworkKind.WHATS_APP) R.string.ci_add_description else R.string.ci_add_topic))
            }
        }
    }
}

@Composable
private fun QuickActions(details: ChatDetails, onMute: () -> Unit, onInvite: () -> Unit, onShare: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        val muted = details.notifications == NotificationLevel.MUTE
        if (!details.isSpace) QuickAction(Icons.Default.Notifications, stringResource(if (muted) R.string.ci_unmute else R.string.ci_mute), onMute)
        if (!details.isDirect && details.can.invite) QuickAction(Icons.Default.Add, stringResource(R.string.ci_add), onInvite)
        if (!details.isDirect) QuickAction(Icons.Default.Share, stringResource(R.string.ci_share), onShare)
    }
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** A WhatsApp group's (or community's) permissions: who may edit it, send, add people; approval. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppPermissionsScreen(chat: ChatRef, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = chatInfoViewModel(chat)
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    androidx.compose.material3.Scaffold(
        modifier = modifier,
        topBar = {
            androidx.compose.material3.TopAppBar(
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                title = { Text(stringResource(R.string.ci_group_permissions)) },
            )
        },
        snackbarHost = { androidx.compose.material3.SnackbarHost(snackbar) },
    ) { padding ->
        val details = state.details
        if (details == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator() }
            return@Scaffold
        }
        Column(Modifier.padding(padding).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
            WhatsAppSettings(details, enabled = details.can.changeGroupSettings && !state.busy, viewModel)
        }
    }
}

@Composable
private fun WhatsAppSettings(details: ChatDetails, enabled: Boolean, viewModel: ChatInfoViewModel) {
    Card(null) {
        SwitchRow(stringResource(R.string.ci_only_admins_edit), stringResource(R.string.ci_only_admins_edit_hint), details.onlyAdminsEditInfo == true, enabled) {
            viewModel.change(ChatChange.OnlyAdminsEditInfo(it))
        }
        if (!details.isSpace) {
            SwitchRow(stringResource(R.string.ci_only_admins_send), stringResource(R.string.ci_only_admins_send_hint), details.onlyAdminsSend == true, enabled) {
                viewModel.change(ChatChange.OnlyAdminsSend(it))
            }
        }
        SwitchRow(stringResource(R.string.ci_only_admins_add), stringResource(R.string.ci_only_admins_add_hint), details.onlyAdminsAdd == true, enabled) {
            viewModel.change(ChatChange.OnlyAdminsAdd(it))
        }
        SwitchRow(stringResource(R.string.ci_approval), stringResource(R.string.ci_approval_hint), details.approvalRequired == true, enabled) {
            viewModel.change(ChatChange.ApprovalRequired(it))
        }
        if (!enabled) {
            Text(
                stringResource(R.string.ci_admins_only),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun disappearingLabel(seconds: UInt): String = stringResource(
    when {
        seconds == 0u -> R.string.ci_disappearing_off
        seconds <= 86_400u -> R.string.ci_disappearing_24h
        seconds <= 604_800u -> R.string.ci_disappearing_7d
        else -> R.string.ci_disappearing_90d
    },
)

@Composable
fun notificationLabel(level: NotificationLevel): String = stringResource(
    when (level) {
        NotificationLevel.ALL -> R.string.ci_notify_all
        NotificationLevel.MENTIONS_AND_KEYWORDS -> R.string.ci_notify_mentions
        NotificationLevel.MUTE -> R.string.ci_notify_mute
    },
)

// --- Building blocks, shared by the chat info screens ------------------------------------------

@Composable
fun Card(title: String?, content: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        if (title != null) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 12.dp, bottom = 6.dp, top = 8.dp),
            )
        }
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column { content() }
        }
    }
}

@Composable
fun InfoRow(
    icon: ImageVector? = null,
    title: String,
    subtitle: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    painterIcon: Int? = null,
    onClick: (() -> Unit)? = null,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(title, color = if (enabled) color else color.copy(alpha = 0.5f)) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = when {
            icon != null -> { { Icon(icon, null, tint = if (danger) color else MaterialTheme.colorScheme.onSurfaceVariant) } }
            painterIcon != null -> { { Icon(painterResource(painterIcon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant) } }
            else -> null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    )
}

@Composable
fun ChoiceDialog(title: String, options: List<String>, selected: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEachIndexed { i, label ->
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onPick(i) }.padding(vertical = 4.dp),
                    ) {
                        RadioButton(selected = i == selected, onClick = { onPick(i) })
                        Text(label, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun EditDialog(details: ChatDetails, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var name by remember { mutableStateOf(details.name) }
    var topic by remember { mutableStateOf(details.topic.orEmpty()) }
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ci_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.ci_name)) },
                    singleLine = true,
                    enabled = details.can.rename,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = topic,
                    onValueChange = { topic = it },
                    label = { Text(stringResource(if (details.chat.network == NetworkKind.WHATS_APP) R.string.ci_description else R.string.ci_topic)) },
                    enabled = details.can.changeTopic,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name.trim(), topic.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.ci_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
