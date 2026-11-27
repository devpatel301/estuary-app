package com.example.estuary

import android.app.Application
import com.example.estuary.core.ChatRef
import com.example.estuary.core.CoreHolder
import com.example.estuary.notifications.ChatNotifier
import com.example.estuary.notifications.ChatTarget
import com.example.estuary.notifications.MessageNotifier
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
        MessageNotifier(core, notifier, visibleChats, resources).start(appScope)
    }
}
