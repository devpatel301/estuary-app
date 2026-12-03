package chat.estuary.calls

import chat.estuary.core.ChatRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The Matrix call Estuary is in, if any (one at a time), shared by the call screen and its notification. */
object OngoingCall {

    private val _chat = MutableStateFlow<ChatRef?>(null)

    /** The room of the call the user is in. */
    val chat: StateFlow<ChatRef?> = _chat.asStateFlow()

    fun started(chat: ChatRef) {
        _chat.value = chat
    }

    fun ended(chat: ChatRef) {
        _chat.compareAndSet(chat, null)
    }
}
