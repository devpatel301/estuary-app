package com.example.estuary.notifications

import android.content.res.Resources
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.CoreState
import com.example.estuary.core.chatsFlow
import com.example.estuary.ui.common.eventContentText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Posts a notification when a chat receives a new message while the app process is alive.
 *
 * Interim: it watches the unified chat list, so a notification shows the latest message only.
 * Milestone 5 moves this into the foreground service, fed by per-message events from the core.
 */
class MessageNotifier(
    private val holder: CoreHolder,
    private val notifier: ChatNotifier,
    private val visibleChats: StateFlow<Set<ChatRef>>,
    private val resources: Resources,
) {
    /** Last activity seen per chat. */
    private val seen = HashMap<ChatRef, ULong?>()

    /** Chats with a notification posted by us. */
    private val notified = HashSet<ChatRef>()

    /** Messages older than this were there before we started watching: no notifications. */
    private val startedAtMs = System.currentTimeMillis().toULong()

    fun start(scope: CoroutineScope): Job = scope.launch {
        holder.state
            .map { it is CoreState.Running }
            .distinctUntilChanged()
            .collectLatest { running ->
                if (running) holder.get().chatsFlow().collect(::onChats)
            }
    }

    private fun onChats(chats: List<ChatSummary>) {
        val present = HashSet<ChatRef>(chats.size)
        for (chat in chats) {
            present += chat.chat
            val lastActivity = chat.lastActivityMs
            val previous = seen.put(chat.chat, lastActivity)
            val target = ChatTarget(chat.chat, chat.name, chat.isDirect)

            if (chat.unreadCount == 0u && !chat.isMarkedUnread) {
                if (notified.remove(chat.chat)) notifier.cancelUnlessBubbled(target)
                continue
            }
            val preview = chat.preview ?: continue
            if (chat.invite != null || lastActivity == null || preview.isOwn) continue
            if (lastActivity <= maxOf(previous ?: 0u, startedAtMs)) continue
            if (chat.chat in visibleChats.value) continue

            val sender = preview.senderName ?: chat.name
            notifier.notifyMessages(
                target,
                listOf(
                    NotificationLine(
                        text = resources.eventContentText(preview.content),
                        timestampMs = lastActivity.toLong(),
                        senderName = sender,
                        senderId = sender,
                    ),
                ),
                unreadCount = chat.unreadCount.toInt(),
            )
            notified += chat.chat
        }
        // Chats that disappeared (left, account signed out): drop their notifications.
        val gone = notified.filterNot { it in present }
        for (chat in gone) {
            notified -= chat
            notifier.cancel(ChatTarget(chat, name = "", isDirect = false))
        }
        seen.keys.retainAll(present)
    }
}
