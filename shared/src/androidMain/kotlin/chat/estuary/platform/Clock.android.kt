package chat.estuary.platform

import android.os.SystemClock

actual fun elapsedRealtimeMillis(): Long = SystemClock.elapsedRealtime()

actual val deviceAbi: String = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
