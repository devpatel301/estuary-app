package com.example.estuary.ui.timeline

import android.content.Intent
import android.content.res.Resources
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.ChatRef
import com.example.estuary.core.EventContent
import com.example.estuary.core.MessageBody
import com.example.estuary.core.SendState
import com.example.estuary.core.TimelineEvent
import com.example.estuary.notifications.BubbleResult
import com.example.estuary.notifications.ChatTarget
import com.example.estuary.notifications.NotificationLine
import com.example.estuary.ui.common.InitialsAvatar
import com.example.estuary.ui.common.coreViewModel
import com.example.estuary.ui.common.formatDateDivider
import com.example.estuary.ui.common.formatTime
import com.example.estuary.ui.common.identityColor
import com.example.estuary.ui.common.messageBodyText
import com.example.estuary.ui.common.stateChangeText
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
/**
 * One chat. [onBack] is null where there is nowhere to go back to (inside a bubble).
 * [inBubble]: shown in an Android conversation bubble rather than the app.
 */
fun TimelineScreen(
    chat: ChatRef,
    name: String,
    isDirect: Boolean,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    inBubble: Boolean = false,
) {
    val viewModel = coreViewModel(key = "timeline:${chat.accountId}:${chat.id}") {
        TimelineViewModel(it, chat, isDirect)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val target = remember(chat, name, isDirect) { ChatTarget(chat, name, isDirect) }
    val scope = rememberCoroutineScope()
    val bubbleHint = stringResource(R.string.bubble_needs_approval)

    // While on screen, the chat gets no notifications and its current one goes away.
    LifecycleResumeEffect(target) {
        app.setChatVisible(chat, true)
        app.notifier.cancelUnlessBubbled(target)
        onPauseOrDispose { app.setChatVisible(chat, false) }
    }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                        }
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        InitialsAvatar(name = name, id = chat.id, size = 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    if (!inBubble) {
                        IconButton(onClick = {
                            val lines = listOfNotNull(state.latest?.toNotificationLine(context.resources))
                            when (app.notifier.openBubble(target, lines)) {
                                BubbleResult.Shown -> onBack?.invoke()
                                BubbleResult.NeedsConversationApproval ->
                                    scope.launch { snackbar.showSnackbar(bubbleHint) }
                                BubbleResult.Blocked -> context.startActivity(
                                    Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                )
                            }
                        }) {
                            Icon(
                                painterResource(R.drawable.ic_open_bubble),
                                stringResource(R.string.timeline_open_bubble),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = { Composer(onSend = viewModel::send) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val rows = state.rows
        if (rows == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        TimelineList(rows, state, padding, viewModel)
    }
}

@Composable
private fun TimelineList(
    rows: List<TimelineRow>,
    state: TimelineUiState,
    padding: PaddingValues,
    viewModel: TimelineViewModel,
) {
    val listState = rememberLazyListState()
    val newestFirst = remember(rows) { rows.asReversed() }

    // Near the oldest loaded message (end of the reversed list): fetch older history.
    LaunchedEffect(listState, rows.size) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible >= rows.size - PAGINATION_THRESHOLD) viewModel.loadOlder()
            }
    }
    // The chat is on screen: new messages count as read.
    LaunchedEffect(rows.lastOrNull()?.key) { viewModel.markAsRead() }

    LazyColumn(
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = padding.calculateTopPadding() + 8.dp,
            bottom = padding.calculateBottomPadding() + 8.dp,
        ),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(newestFirst, key = { it.key }, contentType = { it::class }) { row ->
            when (row) {
                is TimelineRow.Bubble -> MessageBubble(row)
                is TimelineRow.Notice -> CenteredNote(stateChangeText(row.change))
                is TimelineRow.DateDivider -> DateChip(formatDateDivider(row.timestampMs))
                is TimelineRow.ReadMarker -> ReadMarker()
                is TimelineRow.Start -> CenteredNote(stringResource(R.string.timeline_start))
            }
        }
        if (state.paginating) {
            item(key = "paginating") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
}

private const val PAGINATION_THRESHOLD = 10

@Composable
private fun MessageBubble(row: TimelineRow.Bubble) {
    val event = row.event
    val own = event.isOwn
    val big = 18.dp
    val small = 4.dp
    val shape = if (own) {
        RoundedCornerShape(
            topStart = big,
            topEnd = if (row.groupStart) big else small,
            bottomEnd = if (row.groupEnd) big else small,
            bottomStart = big,
        )
    } else {
        RoundedCornerShape(
            topStart = if (row.groupStart) big else small,
            topEnd = big,
            bottomEnd = big,
            bottomStart = if (row.groupEnd) big else small,
        )
    }
    val container = if (own) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val onContainer = if (own) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface

    Column(
        horizontalAlignment = if (own) Alignment.End else Alignment.Start,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (row.groupStart) 8.dp else 2.dp)
            .padding(start = if (own) 48.dp else 0.dp, end = if (own) 0.dp else 48.dp),
    ) {
        if (row.showSender) {
            Text(
                event.senderName ?: event.senderId,
                style = MaterialTheme.typography.labelLarge,
                color = identityColor(event.senderId),
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp, bottom = 2.dp),
            )
        }
        Surface(shape = shape, color = container, contentColor = onContainer, modifier = Modifier.widthIn(max = 520.dp)) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp)) {
                BubbleBody(event.content, event.senderName ?: event.senderId)
                BubbleFooter(event.timestampMs, event.isEdited, event.sendState, own)
            }
        }
    }
}

@Composable
private fun BubbleBody(content: com.example.estuary.core.EventContent, senderName: String) {
    val body = (content as? com.example.estuary.core.EventContent.Message)?.body ?: return
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (body) {
        is MessageBody.Text -> SelectionContainer {
            Text(body.text, style = MaterialTheme.typography.bodyLarge)
        }
        is MessageBody.Emote -> Text(
            "* $senderName ${body.text}",
            style = MaterialTheme.typography.bodyLarge,
            fontStyle = FontStyle.Italic,
        )
        is MessageBody.Notice -> Text(body.text, style = MaterialTheme.typography.bodyLarge, color = muted)
        is MessageBody.Redacted,
        is MessageBody.UnableToDecrypt,
        is MessageBody.Unsupported,
        -> Text(
            messageBodyText(body),
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = muted,
        )
        is MessageBody.Media,
        is MessageBody.Poll,
        -> Text(messageBodyText(body), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ColumnScope.BubbleFooter(timestampMs: ULong, edited: Boolean, sendState: SendState, own: Boolean) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.align(Alignment.End).padding(top = 2.dp),
    ) {
        if (edited) {
            Text(stringResource(R.string.timeline_edited), style = MaterialTheme.typography.labelSmall, color = muted)
        }
        Text(remember(timestampMs) { formatTime(timestampMs) }, style = MaterialTheme.typography.labelSmall, color = muted)
        if (own) {
            when (sendState) {
                SendState.Sending -> Text("…", style = MaterialTheme.typography.labelSmall, color = muted)
                SendState.Sent -> Icon(
                    Icons.Default.Check,
                    contentDescription = stringResource(R.string.timeline_sent),
                    tint = muted,
                    modifier = Modifier.size(14.dp),
                )
                is SendState.Failed -> Icon(
                    Icons.Default.Warning,
                    contentDescription = stringResource(R.string.timeline_send_failed),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun CenteredNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
    )
}

@Composable
private fun DateChip(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ReadMarker() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(R.string.timeline_new_messages),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
    }
}

/** Message input; sits above the navigation bar and moves up with the keyboard. */
@Composable
private fun Composer(onSend: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            TextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(stringResource(R.string.composer_placeholder)) },
                maxLines = 6,
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = {
                    onSend(text.trim())
                    text = ""
                },
                enabled = text.isNotBlank(),
                modifier = Modifier.size(56.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.composer_send))
            }
        }
    }
}

/** The event as a notification line (shown if a bubble collapses into its notification). */
private fun TimelineEvent.toNotificationLine(resources: Resources): NotificationLine {
    val text = when (val content = content) {
        is EventContent.Message -> resources.messageBodyText(content.body)
        is EventContent.State -> resources.stateChangeText(content.change)
    }
    return NotificationLine(
        text = text,
        timestampMs = timestampMs.toLong(),
        senderName = if (isOwn) null else senderName ?: senderId,
        senderId = senderId,
    )
}
