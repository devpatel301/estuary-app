package chat.estuary.platform

import androidx.compose.runtime.Composable

// Dates and times as the user's locale writes them, in their time zone. Calendar arithmetic is
// common code (kotlinx-datetime); only the wording is the platform's.

/** Time of day: "14:05", "2:05 PM". */
expect fun localTimeText(epochMs: Long): String

/** Short date: "28/11/2026". */
expect fun localShortDateText(epochMs: Long): String

/** Long date: "28 November 2026". */
expect fun localLongDateText(epochMs: Long): String

/** Short date and time: "28/11/2026, 14:05". */
expect fun localDateTimeText(epochMs: Long): String

/** Short weekday: "Mon". */
expect fun localWeekdayText(epochMs: Long): String

/** Whether times are picked on a 24-hour clock (the system's setting where it has one). */
@Composable
expect fun is24HourClock(): Boolean

/**
 * A day and time, the month abbreviated and the year only when it isn't this year: "Dec 13,
 * 2:05 PM", "13 Dec 2025, 14:05" (a poll's closing time).
 */
expect fun localDayTimeText(epochMs: Long): String

/** Weekday, day, month and time, abbreviated: "Fri, 12 Dec, 09:00" (a scheduled message's time). */
expect fun localWeekdayDateTimeText(epochMs: Long): String

/** Weekday, day and month, abbreviated: "Fri, 20 Nov" (live location's end, far off). */
expect fun localWeekdayDateText(epochMs: Long): String

/** A span of time, abbreviated: "Fri, 12 Dec, 18:30 – 20:30" (an event's). */
expect fun localDateTimeRangeText(startMs: Long, endMs: Long): String

/** How long ago [epochMs] was, to the minute: "5 minutes ago" (the date and time where the platform has no such text). */
expect fun localRelativeTimeText(epochMs: Long): String
