package chat.estuary.platform

import android.text.format.DateUtils

actual fun localDayTimeText(epochMs: Long): String = DateUtils.formatDateTime(
    AndroidContext.app,
    epochMs,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
)

actual fun localWeekdayDateTimeText(epochMs: Long): String = DateUtils.formatDateTime(
    AndroidContext.app,
    epochMs,
    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
)

actual fun localWeekdayDateText(epochMs: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("EEE, d MMM", java.util.Locale.getDefault())
        .format(java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()))

actual fun localDateTimeRangeText(startMs: Long, endMs: Long): String = DateUtils.formatDateRange(
    AndroidContext.app,
    startMs,
    endMs,
    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
)

actual fun localRelativeTimeText(epochMs: Long): String =
    DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
