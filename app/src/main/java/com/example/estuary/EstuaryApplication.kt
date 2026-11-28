package com.example.estuary

import android.app.Application
import com.example.estuary.core.ChatRef
import com.example.estuary.core.CoreHolder
import com.example.estuary.notifications.ChatNotifier
import com.example.estuary.notifications.ChatTarget
import com.example.estuary.notifications.MessageNotifier
import com.example.estuary.service.SyncService
import com.example.estuary.core.CoreState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.example.estuary.ui.theme.AppearanceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class EstuaryApplication : Application() {

    /** Lives as long as the process. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The Rust core. Its data lives in noBackupFilesDir: E2EE state must never be restored. */
    val core: CoreHolder by lazy { CoreHolder(this, appScope) }

    val notifier: ChatNotifier by lazy { ChatNotifier(this) }

    /** Voice notes and audio files, through the playback service. */
    val voicePlayer: com.example.estuary.media.VoicePlayer by lazy { com.example.estuary.media.VoicePlayer(this) }

    /** Message notifications; run by [SyncService] while it is up. */
    val messageNotifier: MessageNotifier by lazy { MessageNotifier(core, notifier, visibleChats, resources) }

    /** Theme choices (color source); read by [com.example.estuary.ui.theme.EstuaryTheme]. */
    val appearance: AppearanceStore by lazy { AppearanceStore(this) }

    /** A verification request from another Matrix session the user chose to open: (account id, request). */
    val pendingVerification = MutableStateFlow<Pair<String, com.example.estuary.core.MatrixVerification>?>(null)

    /** A message to scroll to once its chat opens (a search result): (chat, event id). */
    val pendingFocus = MutableStateFlow<Pair<ChatRef, String>?>(null)

    private val _visibleChats = MutableStateFlow<Set<ChatRef>>(emptySet())

    /** Chats currently on screen (in the app or a bubble); they get no notifications. */
    val visibleChats: StateFlow<Set<ChatRef>> = _visibleChats.asStateFlow()

    fun setChatVisible(chat: ChatRef, visible: Boolean) =
        _visibleChats.update { if (visible) it + chat else it - chat }

    private val _openChatRequests = MutableStateFlow<ChatTarget?>(null)

    /** A chat to open in the main UI, from a notification or launcher shortcut. */
    val openChatRequests: StateFlow<ChatTarget?> = _openChatRequests.asStateFlow()

    fun requestOpenChat(target: ChatTarget) {
        _openChatRequests.value = target
    }

    /** Takes the pending request, if it is still [target] (so it is handled once). */
    fun consumeOpenChat(target: ChatTarget): Boolean = _openChatRequests.compareAndSet(target, null)

    override fun onCreate() {
        super.onCreate()
        notifier.createChannels()
        // Keep the connections open whenever there is an account (e.g. right after the first
        // sign-in). Starting it only works while the app is in the foreground; boot and the
        // system's restarts of the sticky service cover the rest.
        appScope.launch {
            core.state
                .map { it is CoreState.Running && it.accounts.isNotEmpty() }
                .distinctUntilChanged()
                .collect { if (it) SyncService.start(this@EstuaryApplication) }
        }
    }
}
