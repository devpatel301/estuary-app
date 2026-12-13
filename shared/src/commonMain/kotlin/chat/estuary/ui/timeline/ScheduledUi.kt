package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.platform.toast
import chat.estuary.app.LocalApp
import chat.estuary.platform.epochMillis
import chat.estuary.platform.localWeekdayDateTimeText
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import org.jetbrains.compose.resources.painterResource
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.AppPopup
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.core.ChatRef
import chat.estuary.scheduled.ScheduledMessage
import chat.estuary.ui.common.PickDateTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch

/** A scheduled time as shown: "Fri, 12 Dec, 09:00". */
fun scheduledTime(atMs: Long): String = localWeekdayDateTimeText(atMs)

/** "Send later": quick times, or a set date and time. [onPick] gets it as Unix ms. */
@Composable
fun ScheduleSendDialog(onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    val platform = LocalApp.current.platform
    val scheduled = LocalApp.current.scheduled
    var custom by remember { mutableStateOf(false) }
    if (custom) {
        PickDateTime(
            title = stringResource(Res.string.schedule_pick_time),
            onPicked = { at ->
                if (at <= epochMillis()) {
                    platform.toast(Res.string.schedule_past)
                } else {
                    onPick(at)
                }
            },
            onDismiss = { custom = false },
        )
        return
    }
    val choices = remember {
        val zone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        val today = now.toLocalDateTime(zone).date
        fun at(day: LocalDate, hour: Int) = LocalDateTime(day.year, day.month, day.day, hour, 0).toInstant(zone)
        val inHour = Instant.fromEpochSeconds((now.epochSeconds + 3600) / 60 * 60)
        val tonight = at(today, 20)
        buildList {
            add(Res.string.schedule_in_hour to inHour)
            if (tonight > now + 30.minutes) add(Res.string.schedule_tonight to tonight)
            add(Res.string.schedule_tomorrow to at(today.plus(1, DateTimeUnit.DAY), 9))
        }.map { (label, at) -> label to at.toEpochMilliseconds() }
    }
    SheetDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(Res.drawable.ic_schedule), null) },
        title = { Text(stringResource(Res.string.schedule_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val item = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                choices.forEach { (label, at) ->
                    ListItem(
                        headlineContent = { Text(stringResource(label)) },
                        supportingContent = { Text(scheduledTime(at)) },
                        colors = item,
                        modifier = Modifier.clickable { onPick(at) },
                    )
                }
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.schedule_custom)) },
                    colors = item,
                    modifier = Modifier.clickable { custom = true },
                )
                Text(
                    stringResource(Res.string.schedule_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (!scheduled.exact) {
                    ListItem(
                        headlineContent = { Text(stringResource(Res.string.schedule_exact)) },
                        supportingContent = { Text(stringResource(Res.string.schedule_exact_summary)) },
                        colors = item,
                        modifier = Modifier.clickable { scheduled.requestExact() },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

/** The scheduled messages of [chat], over the composer: "2 scheduled messages · next Fri 09:00". */
@Composable
fun ScheduledBar(chat: ChatRef, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val all by LocalApp.current.scheduled.flow.collectAsStateWithLifecycle()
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
                painterResource(Res.drawable.ic_schedule),
                null,
                tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            val next = here.minOf { it.atMs }
            Text(
                pluralStringResource(Res.plurals.scheduled_count, here.size, here.size) + " · " +
                    (if (failed) stringResource(Res.string.scheduled_failed) else stringResource(Res.string.scheduled_next, scheduledTime(next))),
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
    val app = LocalApp.current
    val all by LocalApp.current.scheduled.flow.collectAsStateWithLifecycle()
    val here = all.filter { it.chat == chat }
    var moving by remember { mutableStateOf<ScheduledMessage?>(null) }
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp).verticalScroll(rememberScrollState())) {
            Text(
                stringResource(Res.string.scheduled_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            here.forEachIndexed { i, message ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                Column(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(
                        when {
                            message.failed -> stringResource(Res.string.scheduled_failed)
                            message.attempts > 0 -> stringResource(Res.string.scheduled_retrying)
                            else -> stringResource(Res.string.scheduled_for, scheduledTime(message.atMs))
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
                        TextButton(onClick = { app.scheduled.remove(message.id) }) {
                            Text(stringResource(Res.string.scheduled_delete), color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(onClick = { moving = message }) { Text(stringResource(Res.string.scheduled_change_time)) }
                        if (message.failed) {
                            TextButton(onClick = { app.scheduled.retry(message) }) {
                                Text(stringResource(Res.string.scheduled_retry))
                            }
                        } else {
                            TextButton(onClick = { app.appScope.launch { app.scheduled.send(message) } }) {
                                Text(stringResource(Res.string.scheduled_send_now))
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
                app.scheduled.put(message.copy(atMs = at, attempts = 0, retryAtMs = null))
                moving = null
            },
            onDismiss = { moving = null },
        )
    }
    val empty = here.isEmpty()
    LaunchedEffect(empty) { if (empty) onDismiss() }
}
