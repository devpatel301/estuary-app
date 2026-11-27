package com.example.estuary.ui.inbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.estuary.core.Account
import com.example.estuary.core.ChatRef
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
import kotlinx.coroutines.flow.update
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
    /** All accounts, for starting chats. */
    val accounts: List<Account> = emptyList(),
    /** The account whose connection is in the worst state, unless all are connected. */
    val connectionIssue: Account? = null,
    /** Invitations with an accept/decline request in flight. */
    val respondingInvites: Set<ChatRef> = emptySet(),
)

data class StartChatState(val busy: Boolean = false, val error: String? = null)

class InboxViewModel(private val holder: CoreHolder) : ViewModel() {

    private val filter = MutableStateFlow(InboxFilter.All)

    private val chats: Flow<List<ChatSummary>?> = flow {
        emit(null)
        emitAll(holder.get().chatsFlow())
    }

    private val responding = MutableStateFlow<Set<ChatRef>>(emptySet())

    val state: StateFlow<InboxUiState> =
        combine(chats, filter, holder.state, responding) { chats, filter, core, responding ->
            InboxUiState(
                chats = chats?.let { list ->
                    filter.network?.let { network -> list.filter { it.chat.network == network } } ?: list
                },
                filter = filter,
                accounts = (core as? CoreState.Running)?.accounts.orEmpty(),
                connectionIssue = (core as? CoreState.Running)?.accounts?.let(::worstConnection),
                respondingInvites = responding,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxUiState())

    private val _messages = Channel<String>(Channel.BUFFERED)

    /** One-off messages for a snackbar. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _startChat = MutableStateFlow(StartChatState())
    val startChat: StateFlow<StartChatState> = _startChat.asStateFlow()

    private val _openChat = Channel<ChatSummary>(Channel.BUFFERED)

    /** Chats to navigate to once started. */
    val openChat: Flow<ChatSummary> = _openChat.receiveAsFlow()

    fun setFilter(value: InboxFilter) {
        filter.value = value
    }

    /** Opens or creates a chat with [address] (a user, room or phone number) from [accountId]. */
    fun startChat(accountId: String, address: String) {
        if (_startChat.value.busy || address.isBlank()) return
        _startChat.value = StartChatState(busy = true)
        viewModelScope.launch {
            try {
                val chat = holder.get().startChat(accountId, address.trim())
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

    /** Accepting opens the chat; declining just removes it from the list (the core updates it). */
    fun respondToInvite(chat: ChatSummary, accept: Boolean) {
        if (chat.chat in responding.value) return
        responding.update { it + chat.chat }
        viewModelScope.launch {
            try {
                holder.get().respondToInvite(chat.chat, accept)
                if (accept) _openChat.send(chat.copy(invite = null))
            } catch (e: CoreException) {
                _messages.send(e.userMessage())
            } finally {
                responding.update { it - chat.chat }
            }
        }
    }
}

/** Picks the account to show in the connection banner: errors first, then offline, then connecting. */
internal fun worstConnection(accounts: List<Account>): Account? =
    accounts
        .filter { it.connection != ConnectionState.Connected }
        .maxByOrNull {
            when (it.connection) {
                is ConnectionState.SignedOut -> 4
                is ConnectionState.Error -> 3
                ConnectionState.Offline -> 2
                ConnectionState.Connecting -> 1
                ConnectionState.Connected -> 0
            }
        }
