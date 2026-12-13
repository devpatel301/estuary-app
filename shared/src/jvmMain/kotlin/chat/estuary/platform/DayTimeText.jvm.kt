package chat.estuary.platform

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

actual fun localDayTimeText(epochMs: Long): String {
    val at = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
    val template = if (at.year == ZonedDateTime.now().year) "MMMdjm" else "yMMMdjm"
    return at.format(DateTimeFormatter.ofLocalizedPattern(template))
}

actual fun localWeekdayDateTimeText(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedPattern("EEEMMMdjm"))

actual fun localWeekdayDateText(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedPattern("EEEMMMd"))

actual fun localDateTimeRangeText(startMs: Long, endMs: Long): String {
    val start = localWeekdayDateTimeText(startMs)
    if (endMs <= startMs) return start
    val zone = ZoneId.systemDefault()
    val sameDay = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate() == Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
    return start + " – " + if (sameDay) localTimeText(endMs) else localWeekdayDateTimeText(endMs)
}

// The JDK has no localised "5 minutes ago".
actual fun localRelativeTimeText(epochMs: Long): String = localDayTimeText(epochMs)
