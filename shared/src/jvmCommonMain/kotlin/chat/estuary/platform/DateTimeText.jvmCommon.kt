package chat.estuary.platform

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

private val timeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val shortDateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
private val longDateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
private val dateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

private fun local(epochMs: Long): ZonedDateTime = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())

actual fun localTimeText(epochMs: Long): String = local(epochMs).format(timeFormatter)

actual fun localShortDateText(epochMs: Long): String = local(epochMs).format(shortDateFormatter)

actual fun localLongDateText(epochMs: Long): String = local(epochMs).format(longDateFormatter)

actual fun localDateTimeText(epochMs: Long): String = local(epochMs).format(dateTimeFormatter)

actual fun localWeekdayText(epochMs: Long): String =
    local(epochMs).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
