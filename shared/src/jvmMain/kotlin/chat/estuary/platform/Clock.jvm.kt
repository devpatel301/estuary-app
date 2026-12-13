package chat.estuary.platform

actual fun elapsedRealtimeMillis(): Long = System.nanoTime() / 1_000_000

actual val deviceAbi: String = System.getProperty("os.arch").orEmpty()
