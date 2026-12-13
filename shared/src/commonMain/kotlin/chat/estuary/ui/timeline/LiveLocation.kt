package chat.estuary.ui.timeline

import chat.estuary.core.ChatRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sharing the device's live location with Matrix chats for a while (Android: a foreground
 * service that keeps sending it). From [chat.estuary.app.AppServices.liveLocation].
 */
interface LiveLocationSharing {
    /** Whether this device can share it live. */
    val available: Boolean

    /** The chats it's shared with now, and until when (epoch milliseconds). */
    val active: StateFlow<Map<ChatRef, Long>>

    fun start(chat: ChatRef, durationMs: Long)

    fun stop(chat: ChatRef)
}

/** A device that doesn't share its location live. */
object NoLiveLocation : LiveLocationSharing {
    override val available: Boolean get() = false
    override val active: StateFlow<Map<ChatRef, Long>> = MutableStateFlow<Map<ChatRef, Long>>(emptyMap()).asStateFlow()

    override fun start(chat: ChatRef, durationMs: Long) = Unit

    override fun stop(chat: ChatRef) = Unit
}
