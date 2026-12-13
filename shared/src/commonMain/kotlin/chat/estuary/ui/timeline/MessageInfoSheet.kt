package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.resources.*
import chat.estuary.ui.common.AppPopup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.estuary.core.CoreException
import chat.estuary.core.MessageInfo
import chat.estuary.core.ReadReceipt
import chat.estuary.core.TimelineEvent
import chat.estuary.core.userMessage
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.eventContentText
import chat.estuary.ui.common.formatDateDivider
import chat.estuary.ui.common.formatTime
import org.jetbrains.compose.resources.stringResource

/**
 * "Message info" for [event]: when it was sent and edited, who read it and (where the network
 * says so) who it reached, each with their picture, name and time. [load] fetches it from the
 * core; [readsOnlyNote]: explain that the network only reports reads (Matrix).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageInfoSheet(
    event: TimelineEvent,
    accountId: String,
    load: suspend () -> MessageInfo,
    onDismiss: () -> Unit,
    readsOnlyNote: Boolean = false,
) {
    var info by remember { mutableStateOf<MessageInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(event.eventId) {
        try {
            info = load()
        } catch (e: CoreException) {
            error = e.userMessage()
        }
    }
    val colors = MaterialTheme.colorScheme
    // A person in the lists opens their profile (the sheet closes first).
    val openPerson = LocalOpenPerson.current
    val onPerson: ((ReadReceipt) -> Unit)? = openPerson?.let { open ->
        { receipt ->
            onDismiss()
            open.open(receipt.userId, receipt.name, receipt.avatarUrl)
        }
    }
    AppPopup(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            item(key = "title") {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                    Text(stringResource(Res.string.message_info), style = MaterialTheme.typography.titleLarge)
                    Text(
                        eventContentText(event.content),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            val shown = info
            when {
                error != null -> item(key = "error") {
                    Text(
                        error.orEmpty(),
                        color = colors.error,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                    )
                }
                shown == null -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    }
                }
                else -> {
                    item(key = "sent") {
                        InfoLine(stringResource(Res.string.message_info_sent), dateAndTime(shown.sentMs))
                    }
                    if (event.isEdited || shown.editedMs != null) {
                        item(key = "edited") {
                            InfoLine(
                                stringResource(Res.string.message_info_edited),
                                shown.editedMs?.let { dateAndTime(it) }.orEmpty(),
                            )
                        }
                    }
                    shown.historySharedBy?.let { by ->
                        item(key = "shared") {
                            Text(
                                stringResource(Res.string.message_info_history_shared, by),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                            )
                        }
                    }
                    item(key = "read-header") {
                        HorizontalDivider(Modifier.padding(top = 8.dp))
                        SectionTitle(stringResource(Res.string.message_info_read_by))
                    }
                    people("read", shown.readBy, accountId, onPerson)
                    if (shown.tracksDelivery) {
                        item(key = "delivered-header") {
                            HorizontalDivider(Modifier.padding(top = 8.dp))
                            SectionTitle(stringResource(Res.string.message_info_delivered_to))
                        }
                        people("delivered", shown.deliveredTo, accountId, onPerson)
                    } else if (readsOnlyNote) {
                        item(key = "note") {
                            Text(
                                stringResource(Res.string.message_info_reads_only),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One person per row, or "No one yet". */
private fun LazyListScope.people(
    section: String,
    receipts: List<ReadReceipt>,
    accountId: String,
    onPerson: ((ReadReceipt) -> Unit)?,
) {
    if (receipts.isEmpty()) {
        item(key = "$section-none") {
            Text(
                stringResource(Res.string.message_info_nobody),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }
        return
    }
    items(receipts, key = { "$section-${it.userId}" }) { receipt ->
        val name = receipt.name ?: receipt.userId
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = onPerson != null) { onPerson?.invoke(receipt) }
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            InitialsAvatar(name, receipt.userId, size = 40.dp, avatarUrl = receipt.avatarUrl, accountId = accountId)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    receipt.timestampMs?.let { dateAndTime(it) } ?: stringResource(Res.string.message_info_no_time),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** "Today at 10:05", "Yesterday at 22:10", "12 March 2026 at 09:00". */
@Composable
private fun dateAndTime(ms: ULong): String =
    stringResource(Res.string.timeline_seen_at, formatDateDivider(ms), remember(ms) { formatTime(ms) })
