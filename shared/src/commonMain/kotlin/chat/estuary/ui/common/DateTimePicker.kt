package chat.estuary.ui.common

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import chat.estuary.platform.is24HourClock
import chat.estuary.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A day from today on, then a time on it: [onPicked] gets it as Unix ms (in the phone's time
 * zone). [title] heads the time step.
 */
@OptIn(ExperimentalTime::class)
@Composable
fun PickDateTime(title: String, onPicked: (Long) -> Unit, onDismiss: () -> Unit) {
    var dayUtc by remember { mutableStateOf<Long?>(null) }
    val picked = dayUtc
    if (picked == null) {
        // The date picker counts in UTC days.
        val today = remember { Clock.System.todayIn(TimeZone.currentSystemDefault()).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() }
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = today,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
            },
        )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = { dayUtc = dateState.selectedDateMillis }) {
                    Text(stringResource(Res.string.poll_next))
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
        ) {
            DatePicker(state = dateState)
        }
    } else {
        val soon = remember { (Clock.System.now() + 1.hours).toLocalDateTime(TimeZone.currentSystemDefault()).time }
        val timeState = rememberTimePickerState(
            initialHour = soon.hour,
            initialMinute = 0,
            is24Hour = is24HourClock(),
        )
        SheetDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val day = Instant.fromEpochMilliseconds(picked).toLocalDateTime(TimeZone.UTC).date
                    onPicked(
                        LocalDateTime(day, LocalTime(timeState.hour, timeState.minute))
                            .toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds(),
                    )
                }) { Text(stringResource(Res.string.poll_set)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
}
