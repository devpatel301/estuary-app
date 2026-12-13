package chat.estuary.platform

import kotlinx.datetime.todayIn

/**
 * Milliseconds on a monotonic clock, for measuring intervals (never the time of day). On Android
 * it keeps counting while the phone sleeps.
 */
expect fun elapsedRealtimeMillis(): Long

/** The time now, as Unix milliseconds (the wall clock: it can jump when the user sets it). */
@OptIn(kotlin.time.ExperimentalTime::class)
fun epochMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

/** The CPU architecture the app runs on ("arm64-v8a", "aarch64"), for diagnostics. */
expect val deviceAbi: String

/** Today's date where the user is, as ISO text ("2026-12-13"): for file names. */
@OptIn(kotlin.time.ExperimentalTime::class)
fun localToday(): String = kotlin.time.Clock.System.todayIn(kotlinx.datetime.TimeZone.currentSystemDefault()).toString()
