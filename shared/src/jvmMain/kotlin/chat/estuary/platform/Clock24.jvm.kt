package chat.estuary.platform

import androidx.compose.runtime.Composable
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

/** As the locale writes times: 24-hour when its short time pattern counts hours 0–23 (H) or 1–24 (k). */
@Composable
actual fun is24HourClock(): Boolean =
    DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, Locale.getDefault())
        .let { 'H' in it || 'k' in it }
