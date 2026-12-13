package chat.estuary.ui.share

import chat.estuary.app.AppServices
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.ui.common.with
import chat.estuary.platform.toast
import chat.estuary.app.LocalApp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreException
import chat.estuary.core.InboxQuery
import chat.estuary.core.inboxFlow
import chat.estuary.core.userMessage
import chat.estuary.resources.*
import chat.estuary.share.SharePayload
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.media.Draft
import chat.estuary.ui.media.sendDrafts
import chat.estuary.ui.timeline.Drafts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Pick the chats (any account) for what another app shared. One chat opens it with the text in
 * the composer or the files in the send preview (captions, editing); several get it sent as is.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(onBack: () -> Unit, onOpenChat: (ChatSummary) -> Unit, modifier: Modifier = Modifier) {
    val platform = LocalApp.current.platform
    val app = LocalApp.current
    val share = remember { app.activeShare }
    if (share == null) {
        // Nothing to share any more (e.g. the app was restarted on this screen).
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var query by remember { mutableStateOf("") }
    val chosen = remember { mutableStateListOf<ChatSummary>() }
    val chatsFlow = remember(query) {
        flow { emitAll(app.core.get().inboxFlow(InboxQuery(name = query.ifBlank { null }), 100)) }
    }
    val page by chatsFlow.collectAsStateWithLifecycle(initialValue = null)
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) }
                },
                title = { Text(stringResource(Res.string.share_to)) },
            )
        },
        floatingActionButton = {
            if (chosen.isNotEmpty()) {
                val one = chosen.size == 1
                ExtendedFloatingActionButton(
                    onClick = {
                        val targets = chosen.toList()
                        app.activeShare = null
                        if (one) {
                            deliverToChat(app, targets.single().chat, share)
                            onOpenChat(targets.single())
                        } else {
                            sendToChats(app, share, targets.map { it.chat })
                            platform.toast(Res.plurals.share_sending.with(targets.size, targets.size))
                            onBack()
                        }
                    },
                    icon = { Icon(if (one) Icons.AutoMirrored.Filled.ArrowForward else Icons.AutoMirrored.Filled.Send, null) },
                    text = {
                        Text(
                            if (one) stringResource(Res.string.share_continue)
                            else pluralStringResource(Res.plurals.share_send_n, chosen.size, chosen.size),
                        )
                    },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SharePreview(share)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(Res.string.forward_search)) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (chosen.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                ) {
                    chosen.forEach { chat ->
                        InputChip(
                            selected = true,
                            onClick = { chosen.removeAll { it.chat == chat.chat } },
                            label = { Text(chat.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(18.dp)) },
                        )
                    }
                }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), modifier = Modifier.fillMaxSize()) {
                items(page?.chats.orEmpty().filter { it.invite == null }, key = { "${it.chat.accountId}/${it.chat.id}" }) { chat ->
                    val selected = chosen.any { it.chat == chat.chat }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { if (selected) chosen.removeAll { it.chat == chat.chat } else chosen.add(chat) }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        InitialsAvatar(
                            chat.name,
                            chat.chat.id,
                            size = 44.dp,
                            network = chat.chat.network,
                            avatarUrl = chat.avatarUrl,
                            accountId = chat.chat.accountId,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(chat.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Checkbox(checked = selected, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

/** The shared text and up to four of the pictures, so it's clear what's being sent. */
@Composable
private fun SharePreview(share: SharePayload) {
    val tools = LocalApp.current.mediaTools
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (share.uris.isNotEmpty()) {
                val pictures = remember(share) {
                    share.uris.filter { tools.mimeType(it)?.startsWith("image/") == true }.take(4)
                }
                if (pictures.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pictures.forEach { uri ->
                            coil3.compose.AsyncImage(
                                model = uri,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)),
                            )
                        }
                    }
                }
                Text(
                    pluralStringResource(Res.plurals.share_files, share.uris.size, share.uris.size),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            share.text?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Hands [share] to [chat] before it opens: files go to its send preview (the text as the first
 * caption), text alone to its composer.
 */
fun deliverToChat(app: AppServices, chat: ChatRef, share: SharePayload) {
    app.putPendingShare(chat, share)
    // Text alone also goes in the draft, in case the chat isn't opened right away (the composer
    // adds it only once).
    val text = share.text
    if (share.uris.isEmpty() && text != null) appendToDraft(app.drafts, chat, text)
}

private fun appendToDraft(drafts: Drafts, chat: ChatRef, text: String) {
    val key = Drafts.key(chat)
    val old = drafts.get(key)
    if (!old.contains(text)) drafts.set(key, if (old.isBlank()) text else "$old\n$text")
}

/** Sends [share] to each of [chats] as it is: files (the text as first caption) or the text. */
fun sendToChats(app: AppServices, share: SharePayload, chats: List<ChatRef>) {
    for (chat in chats) {
        if (share.uris.isNotEmpty()) {
            val drafts = share.uris.map { Draft(it, app.mediaTools.mimeType(it) ?: "application/octet-stream") }
            share.text?.let { drafts.first().caption = it }
            sendDrafts(app, chat, drafts, hd = false, replyTo = null)
        } else {
            val text = share.text ?: continue
            app.appScope.launch {
                try {
                    val timeline = app.core.get().openTimeline(chat)
                    try {
                        timeline.sendText(text, emptyList())
                    } finally {
                        timeline.close()
                    }
                } catch (e: CoreException) {
                    withContext(Dispatchers.Main) { app.platform.toast(e.userMessage()) }
                }
            }
        }
    }
}
