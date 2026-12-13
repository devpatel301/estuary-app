package chat.estuary.ui.whatsapp

import kotlin.time.Duration

/**
 * Keeps the app connected while it is off screen (Android: its foreground service), while
 * something must not drop: pairing a WhatsApp account. From [chat.estuary.app.AppServices.connectionKeeper].
 */
interface ConnectionKeeper {
    fun hold()

    fun release(after: Duration = Duration.ZERO)
}

/** [ConnectionKeeper] where the app stays connected anyway (the desktop, while it runs). */
object AlwaysConnected : ConnectionKeeper {
    override fun hold() = Unit
    override fun release(after: Duration) = Unit
}
