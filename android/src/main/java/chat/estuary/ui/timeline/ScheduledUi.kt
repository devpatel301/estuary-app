package chat.estuary.ui.timeline

import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.AppPopup
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.scheduled.ScheduledMessage
import chat.estuary.scheduled.ScheduledMessages
import chat.estuary.scheduled.ScheduledSender
import chat.estuary.ui.common.PickDateTime
import java.time.ZonedDateTime
import kotlinx.coroutines.launch

/** A scheduled time as shown: "Fri, 12 Dec, 09:00". */
internal fun scheduledTime(context: Context, atMs: Long): String = DateUtils.formatDateTime(
    context,
    atMs,
    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or
        DateUtils.FORMAT_ABBREV_ALL,
)

/** "Send later": quick times, or a set date and time. [onPick] gets it as Unix ms. */
@Composable
fun ScheduleSendDialog(onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var custom by remember { mutableStateOf(false) }
    if (custom) {
        PickDateTime(
            title = stringResource(R.string.schedule_pick_time),
            onPicked = { at ->
                if (at <= System.currentTimeMillis()) {
                    Toast.makeText(context, R.string.schedule_past, Toast.LENGTH_SHORT).show()
                } else {
                    onPick(at)
                }
            },
            onDismiss = { custom = false },
        )
        return
    }
    val choices = remember {
        val now = ZonedDateTime.now()
        buildList {
            add(R.string.schedule_in_hour to now.plusHours(1).withSecond(0).withNano(0))
            val tonight = now.withHour(20).withMinute(0).withSecond(0).withNano(0)
            if (tonight.isAfter(now.plusMinutes(30))) add(R.string.schedule_tonight to tonight)
            add(R.string.schedule_tomorrow to now.plusDays(1).withHour(9).withMinute(0).withSecond(0).withNano(0))
        }.map { (label, at) -> label to at.toInstant().toEpochMilli() }
    }
    SheetDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_schedule), null) },
        title = { Text(stringResource(R.string.schedule_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val item = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                choices.forEach { (label, at) ->
                    ListItem(
                        headlineContent = { Text(stringResource(label)) },
                        supportingContent = { Text(scheduledTime(context, at)) },
                        colors = item,
                        modifier = Modifier.clickable { onPick(at) },
                    )
                }
                ListItem(
                    headlineContent = { Text(stringResource(R.string.schedule_custom)) },
                    colors = item,
                    modifier = Modifier.clickable { custom = true },
                )
                Text(
                    stringResource(R.string.schedule_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (!ScheduledSender.exactAllowed(context)) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.schedule_exact)) },
                        supportingContent = { Text(stringResource(R.string.schedule_exact_summary)) },
                        colors = item,
                        modifier = Modifier.clickable {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                    Uri.parse("package:${context.packageName}"),
                                ),
                            )
                        },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** The scheduled messages of [chat], over the composer: "2 scheduled messages · next Fri 09:00". */
@Composable
fun ScheduledBar(chat: ChatRef, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val all by ScheduledMessages.flow(context).collectAsStateWithLifecycle()
    val here = all.filter { it.chat == chat }
    if (here.isEmpty()) return
    val failed = here.any { it.failed }
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Icon(
                painterResource(R.drawable.ic_schedule),
                null,
                tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            val next = here.minOf { it.atMs }
            Text(
                pluralStringResource(R.plurals.scheduled_count, here.size, here.size) + " · " +
                    (if (failed) stringResource(R.string.scheduled_failed) else stringResource(R.string.scheduled_next, scheduledTime(context, next))),
                style = MaterialTheme.typography.labelLarge,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The scheduled messages of [chat]: send one now, move it, or delete it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledSheet(chat: ChatRef, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val all by ScheduledMessages.flow(context).collectAsStateWithLifecycle()
    val here = all.filter { it.chat == chat }
    var moving by remember { mutableStateOf<ScheduledMessage?>(null) }
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp).verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.scheduled_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            here.forEachIndexed { i, message ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(
                        when {
                            message.failed -> stringResource(R.string.scheduled_failed)
                            message.attempts > 0 -> stringResource(R.string.scheduled_retrying)
                            else -> stringResource(R.string.scheduled_for, scheduledTime(context, message.atMs))
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (message.attempts > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        message.text.body,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { ScheduledMessages.remove(context, message.id) }) {
                            Text(stringResource(R.string.scheduled_delete), color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = { moving = message }) { Text(stringResource(R.string.scheduled_change_time)) }
                        if (message.failed) {
                            TextButton(onClick = { ScheduledSender.retry(context, message) }) {
                                Text(stringResource(R.string.scheduled_retry))
                            }
                        } else {
                            TextButton(onClick = { app.appScope.launch { ScheduledSender.send(app, message) } }) {
                                Text(stringResource(R.string.scheduled_send_now))
                            }
                        }
                    }
                }
            }
        }
    }
    moving?.let { message ->
        ScheduleSendDialog(
            onPick = { at ->
                ScheduledMessages.put(context, message.copy(atMs = at, attempts = 0, retryAtMs = null))
                moving = null
            },
            onDismiss = { moving = null },
        )
    }
    val empty = here.isEmpty()
    LaunchedEffect(empty) { if (empty) onDismiss() }
}
