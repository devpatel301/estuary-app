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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import chat.estuary.R
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * A day from today on, then a time on it: [onPicked] gets it as Unix ms (in the phone's time
 * zone). [title] heads the time step.
 */
@Composable
fun PickDateTime(title: String, onPicked: (Long) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var dayUtc by remember { mutableStateOf<Long?>(null) }
    val picked = dayUtc
    if (picked == null) {
        val today = remember { LocalDate.now().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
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
                    Text(stringResource(R.string.poll_next))
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        ) {
            DatePicker(state = dateState)
        }
    } else {
        val soon = remember { LocalTime.now().plusHours(1) }
        val timeState = rememberTimePickerState(
            initialHour = soon.hour,
            initialMinute = 0,
            is24Hour = android.text.format.DateFormat.is24HourFormat(context),
        )
        SheetDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val day = Instant.ofEpochMilli(picked).atZone(ZoneOffset.UTC).toLocalDate()
                    onPicked(
                        day.atTime(timeState.hour, timeState.minute)
                            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
                    )
                }) { Text(stringResource(R.string.poll_set)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
