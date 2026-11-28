package com.example.estuary.notifications

import android.content.res.Resources
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.CoreState
import com.example.estuary.core.IncomingMessage
import com.example.estuary.core.InboxQuery
import com.example.estuary.core.inboxFlow
import com.example.estuary.core.incomingMessages
import com.example.estuary.ui.common.messageBodyText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Turns the core's new-message events into conversation notifications (run by [SyncService]
 * while it keeps the connections open).
 *
 * Each chat's notification lists its latest unread messages. It goes away when the chat is read,
 * here or on another device, and is not posted for a chat that is on screen.
 *
 * [SyncService]: com.example.estuary.service.SyncService
 */
class MessageNotifier(
    private val holder: CoreHolder,
    private val notifier: ChatNotifier,
    private val visibleChats: StateFlow<Set<ChatRef>>,
    private val resources: Resources,
) {
    /** Every change to the state below runs here, one at a time. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val confined = Dispatchers.Default.limitedParallelism(1)

    private class Shown(var target: ChatTarget, val lines: ArrayDeque<NotificationLine>, val ids: HashSet<String>)

    /** Chats with a notification posted by us. */
    private val shown = HashMap<ChatRef, Shown>()

    fun start(scope: CoroutineScope): Job = scope.launch(confined) {
        holder.state
            .map { it is CoreState.Running }
            .distinctUntilChanged()
            .collectLatest { running ->
                if (!running) return@collectLatest
                val core = holder.get()
                coroutineScope {
                    launch { core.incomingMessages().collect { onMessage(it) } }
                    launch { core.inboxFlow(InboxQuery(), limit = Int.MAX_VALUE).collect { onChats(it.chats) } }
                    launch { visibleChats.collect { chats -> chats.forEach { dismiss(it) } } }
                }
            }
    }

    private fun onMessage(message: IncomingMessage) {
        if (message.chat in visibleChats.value) return
        val target = ChatTarget(message.chat, message.chatName, message.isDirect)
        val entry = shown.getOrPut(message.chat) { Shown(target, ArrayDeque(), HashSet()) }
        entry.target = target
        if (!entry.ids.add(message.eventId)) return
        val sender = message.senderName ?: message.senderId
        entry.lines.addLast(
            NotificationLine(
                text = resources.messageBodyText(message.body),
                timestampMs = message.timestampMs.toLong(),
                senderName = sender,
                senderId = message.senderId,
            ),
        )
        while (entry.lines.size > MAX_LINES) entry.lines.removeFirst()
        notifier.notifyMessages(target, entry.lines.toList(), unreadCount = entry.ids.size)
    }

    /** Drops notifications of chats that were read (anywhere) or are gone. */
    private fun onChats(chats: List<ChatSummary>) {
        val byRef = chats.associateBy { it.chat }
        for (chat in shown.keys.toList()) {
            val summary = byRef[chat]
            if (summary == null || (summary.unreadCount == 0u && !summary.isMarkedUnread)) dismiss(chat)
        }
    }

    private fun dismiss(chat: ChatRef) {
        val entry = shown.remove(chat) ?: return
        notifier.cancelUnlessBubbled(entry.target)
    }

    /** The user replied from the notification: show the reply, quietly, until the chat is read. */
    suspend fun onReplied(target: ChatTarget, text: String) = withContext(confined) {
        val entry = shown[target.chat]
        if (entry == null) {
            notifier.cancelUnlessBubbled(target)
            return@withContext
        }
        entry.lines.addLast(
            NotificationLine(text, System.currentTimeMillis(), senderName = null, senderId = "self"),
        )
        while (entry.lines.size > MAX_LINES) entry.lines.removeFirst()
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = 0, silent = true)
    }

    /** Sending the reply failed: re-post as it was, so the reply field is usable again. */
    suspend fun onReplyFailed(target: ChatTarget) = withContext(confined) {
        val entry = shown[target.chat] ?: return@withContext
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = entry.ids.size, silent = true)
    }

    /** The user marked the chat as read from the notification. */
    suspend fun onMarkedRead(target: ChatTarget) = withContext(confined) {
        shown.remove(target.chat)
        notifier.cancelUnlessBubbled(target)
    }

    private companion object {
        const val MAX_LINES = 8
    }
}
