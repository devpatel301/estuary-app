package com.example.estuary.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.estuary.core.ChatSummary
import com.example.estuary.core.ConnectionState
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.CoreState
import com.example.estuary.core.NetworkKind
import com.example.estuary.core.chatsFlow
import com.example.estuary.core.userMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class InboxFilter(val network: NetworkKind?) {
    All(null),
    Matrix(NetworkKind.MATRIX),
    WhatsApp(NetworkKind.WHATS_APP),
}

data class InboxUiState(
    /** `null` until the first chat list arrives. */
    val chats: List<ChatSummary>? = null,
    val filter: InboxFilter = InboxFilter.All,
    /** Connection of the Matrix account, for the status banner. */
    val connection: ConnectionState? = null,
)

data class StartChatState(val busy: Boolean = false, val error: String? = null)

class InboxViewModel(private val holder: CoreHolder) : ViewModel() {

    private val filter = MutableStateFlow(InboxFilter.All)

    private val chats: Flow<List<ChatSummary>?> = flow {
        emit(null)
        emitAll(holder.get().chatsFlow())
    }

    val state: StateFlow<InboxUiState> =
        combine(chats, filter, holder.state) { chats, filter, core ->
            InboxUiState(
                chats = chats?.let { list ->
                    filter.network?.let { network -> list.filter { it.chat.network == network } } ?: list
                },
                filter = filter,
                connection = (core as? CoreState.Running)?.accounts?.matrix?.connection,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxUiState())

    private val _startChat = MutableStateFlow(StartChatState())
    val startChat: StateFlow<StartChatState> = _startChat.asStateFlow()

    private val _openChat = Channel<ChatSummary>(Channel.BUFFERED)

    /** Chats to navigate to once started. */
    val openChat: Flow<ChatSummary> = _openChat.receiveAsFlow()

    fun setFilter(value: InboxFilter) {
        filter.value = value
    }

    /** Opens or creates a chat for [address]; Matrix only until WhatsApp arrives. */
    fun startChat(address: String) {
        if (_startChat.value.busy || address.isBlank()) return
        _startChat.value = StartChatState(busy = true)
        viewModelScope.launch {
            try {
                val chat = holder.get().startChat(NetworkKind.MATRIX, address.trim())
                _startChat.value = StartChatState()
                _openChat.send(chat)
            } catch (e: CoreException) {
                _startChat.value = StartChatState(error = e.userMessage())
            }
        }
    }

    fun resetStartChat() {
        if (!_startChat.value.busy) _startChat.value = StartChatState()
    }
}
