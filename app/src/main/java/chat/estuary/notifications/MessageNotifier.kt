package chat.estuary.notifications

import chat.estuary.R
import android.content.res.Resources
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.IncomingMessage
import chat.estuary.core.InboxQuery
import chat.estuary.core.inboxFlow
import chat.estuary.core.incomingMessages
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import androidx.core.graphics.drawable.IconCompat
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
 * here or on another device, and is not posted for a chat that is on screen. With
 * [AppPrefs.groupsMentionsOnly], group chats notify only for messages that mention the user.
 *
 * [SyncService]: chat.estuary.service.SyncService
 */
class MessageNotifier(
    private val holder: CoreHolder,
    private val notifier: ChatNotifier,
    private val visibleChats: StateFlow<Set<ChatRef>>,
    private val resources: Resources,
    private val prefs: AppPrefsStore,
    /** Locked chats notify without their name, pictures or text. */
    private val isLocked: (ChatRef) -> Boolean = { false },
) {
    /** Every change to the state below runs here, one at a time. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val confined = Dispatchers.Default.limitedParallelism(1)

    private class Shown(
        var target: ChatTarget,
        val lines: ArrayDeque<NotificationLine>,
        val ids: HashSet<String>,
        var chatIcon: IconCompat? = null,
    )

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

    private suspend fun onMessage(message: IncomingMessage) {
        if (message.chat in visibleChats.value) return
        // Direct chats always notify.
        if (!message.isDirect && !message.isMention && prefs.current.groupsMentionsOnly) return
        val locked = isLocked(message.chat)
        val lockedName = resources.getString(R.string.chat_lock_notification_name)
        val target = if (locked) {
            ChatTarget(message.chat, lockedName, isDirect = true)
        } else {
            ChatTarget(message.chat, message.chatName, message.isDirect)
        }
        val entry = shown.getOrPut(message.chat) { Shown(target, ArrayDeque(), HashSet()) }
        entry.target = target
        if (!entry.ids.add(message.eventId)) return
        val account = message.chat.accountId
        entry.chatIcon = if (locked) null else notifier.icons.icon(account, message.chatAvatar) ?: entry.chatIcon
        val sender = if (locked) lockedName else message.senderName ?: message.senderId
        entry.lines.addLast(
            NotificationLine(
                text = if (locked) {
                    resources.getString(R.string.chat_lock_notification_text)
                } else {
                    resources.notificationText(message.body)
                },
                timestampMs = message.timestampMs.toLong(),
                senderName = sender,
                senderId = message.senderId,
                senderIcon = if (locked || message.isDirect) null else notifier.icons.icon(account, message.senderAvatar),
            ),
        )
        while (entry.lines.size > MAX_LINES) entry.lines.removeFirst()
        // Still unread and not on screen after loading the pictures?
        if (shown[message.chat] !== entry || message.chat in visibleChats.value) return
        notifier.notifyMessages(target, entry.lines.toList(), unreadCount = entry.ids.size, chatIcon = entry.chatIcon)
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
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = 0, silent = true, chatIcon = entry.chatIcon)
    }

    /** Sending the reply failed: re-post as it was, so the reply field is usable again. */
    suspend fun onReplyFailed(target: ChatTarget) = withContext(confined) {
        val entry = shown[target.chat] ?: return@withContext
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = entry.ids.size, silent = true, chatIcon = entry.chatIcon)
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
