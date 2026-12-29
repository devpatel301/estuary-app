package chat.estuary.notifications

import chat.estuary.core.NetworkKind
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.EstuaryCore
import chat.estuary.core.IncomingMessage
import chat.estuary.core.IncomingReaction
import chat.estuary.core.IncomingReactionListener
import chat.estuary.core.RemovedMessage
import chat.estuary.core.RemovedMessageListener
import chat.estuary.core.InboxQuery
import chat.estuary.core.inboxFlow
import chat.estuary.core.incomingMessages
import chat.estuary.prefs.AppPrefs
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.ReactionNotifications
import chat.estuary.prefs.notifiesFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import chat.estuary.platform.elapsedRealtimeMillis
import chat.estuary.platform.epochMillis
import chat.estuary.resources.Res
import chat.estuary.resources.chat_lock_notification_name
import chat.estuary.resources.chat_lock_notification_text
import chat.estuary.resources.notification_reaction
import chat.estuary.resources.notification_reaction_hidden
import chat.estuary.resources.notification_reaction_no_text
import org.jetbrains.compose.resources.getString

/**
 * Turns the core's new-message events into conversation notifications, posted by [notifier] (on
 * Android run by SyncService while it keeps the connections open; on the desktop while the app
 * runs).
 *
 * Each chat's notification lists its latest unread messages. It goes away when the chat is read,
 * here or on another device, and is not posted for a chat that is on screen. With
 * [AppPrefs.groupsMentionsOnly], group chats notify only for messages that mention the user.
 *
 * Reactions of others to the user's messages join the same notification ("Reacted 👍 to: …"), as
 * [AppPrefs.reactionNotifications] says (all chats, direct chats only, or none). They don't make
 * a chat unread, so a notification of only reactions stays until the chat is opened (or swiped).
 *
 * [I]: a picture as the system's notifications take it.
 */
class MessageNotifier<I : Any>(
    private val holder: CoreHolder,
    private val notifier: ChatNotifications<I>,
    private val visibleChats: StateFlow<Set<ChatRef>>,
    private val prefs: AppPrefsStore,
    /** Locked chats notify without their name, pictures or text. */
    private val isLocked: (ChatRef) -> Boolean = { false },
) {
    /** Every change to the state below runs here, one at a time. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val confined = Dispatchers.Default.limitedParallelism(1)

    private class Shown<I : Any>(
        var target: ChatTarget,
        val lines: ArrayDeque<NotificationLine<I>>,
        /** The messages notified (unread). */
        val ids: HashSet<String>,
        var chatIcon: I? = null,
        /** The reactions notified (not counted as unread). */
        val reactionIds: HashSet<String> = HashSet(),
        /**
         * Posted by an earlier run of the app: its messages aren't known, but it goes when the
         * chat is read like any other.
         */
        var restored: Boolean = false,
        /** When the newest message notified was sent. */
        var newestMs: ULong = 0u,
        /** The chat list has had the chat since. */
        var listed: Boolean = false,
    )

    /** Chats with a notification posted by us. */
    private val shown = HashMap<ChatRef, Shown<I>>()

    /** The chats in [shown], for watching only those in the inbox. */
    private val shownChats = MutableStateFlow<Set<ChatRef>>(emptySet())

    private fun entryFor(chat: ChatRef, target: ChatTarget): Shown<I> =
        shown.getOrPut(chat) { Shown(target, ArrayDeque(), HashSet()) }.also { shownChats.value = shown.keys.toSet() }

    private fun forget(chat: ChatRef): Shown<I>? {
        heldPosts.remove(chat)?.cancel()
        lastPosted.remove(chat)
        return shown.remove(chat)?.also { shownChats.value = shown.keys.toSet() }
    }

    /** When each chat's notification was last posted (elapsed realtime), and updates held back since. */
    private val lastPosted = HashMap<ChatRef, Long>()
    private val heldPosts = HashMap<ChatRef, Job>()

    /** Runs the held-back updates (here, one at a time); set while the core runs. */
    private var posting: CoroutineScope? = null

    /**
     * Posts the chat's notification as it is now, at most once per [MIN_POST_INTERVAL_MS] for a
     * chat: catching up on a busy chat is one update with its latest messages rather than one per
     * message (each also republishes the chat's shortcut, and alerts again).
     */
    private fun post(chat: ChatRef) {
        if (chat in heldPosts) return
        val since = lastPosted[chat]?.let { elapsedRealtimeMillis() - it }
        val scope = posting
        if (since == null || since >= MIN_POST_INTERVAL_MS || scope == null) {
            postNow(chat)
            return
        }
        heldPosts[chat] = scope.launch {
            delay(MIN_POST_INTERVAL_MS - since)
            heldPosts.remove(chat)
            postNow(chat)
        }
    }

    private fun postNow(chat: ChatRef) {
        val entry = shown[chat] ?: return
        if (!prefs.current.notifiesFor(chat.network) || chat in visibleChats.value) return
        lastPosted[chat] = elapsedRealtimeMillis()
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = entry.ids.size, chatIcon = entry.chatIcon)
    }

    private val running = MutableStateFlow<Job?>(null)

    /** Starts notifying (once: later calls return the running job). */
    fun start(scope: CoroutineScope): Job {
        while (true) {
            val current = running.value
            if (current != null && current.isActive) return current
            // Started only once it's the one: a loser of a race never runs.
            val job = launch(scope)
            if (running.compareAndSet(current, job)) return job.also { it.start() }
            job.cancel()
        }
    }

    private fun launch(scope: CoroutineScope): Job = scope.launch(confined, start = CoroutineStart.LAZY) {
        holder.state
            .map { it is CoreState.Running }
            .distinctUntilChanged()
            .collectLatest { running ->
                if (!running) return@collectLatest
                val core = holder.get()
                try {
                    watch(core)
                } finally {
                    // Held-back updates die with the scope: drop them, so later ones post.
                    posting = null
                    heldPosts.clear()
                }
            }
    }

    private suspend fun watch(core: EstuaryCore) {
        coroutineScope {
            posting = this
            // Notifications still up from before the app restarted: watched like the others.
            for (target in notifier.posted()) {
                if (target.chat !in shown) entryFor(target.chat, target).restored = true
            }
            launch { core.incomingMessages().collect { onMessage(it) } }
            launch { core.incomingReactions().collect { onReaction(it) } }
            launch { core.removedMessages().collect { onRemoved(it) } }
            // Only the chats with a notification: the whole inbox, re-read after every
            // change, cost a lot while catching up on many chats at once.
            launch {
                shownChats
                    .map { chats -> chats.map { it.id }.distinct().sorted() }
                    .distinctUntilChanged()
                    .collectLatest { ids ->
                        if (ids.isEmpty()) return@collectLatest
                        val watched = ids.toSet()
                        core.inboxFlow(InboxQuery(chatIds = ids), limit = Int.MAX_VALUE)
                            .collect { onChats(watched, it.chats) }
                    }
            }
            launch { visibleChats.collect { chats -> chats.forEach { dismiss(it) } } }
            launch {
                prefs.prefs.map { it.mutedNotificationNetworks }.distinctUntilChanged().collect { muted ->
                    shown.keys.filter { it.network in muted }.forEach { dismiss(it) }
                }
            }
        }
    }

    private suspend fun onMessage(message: IncomingMessage) {
        if (!prefs.current.notifiesFor(message.chat.network) || message.chat in visibleChats.value) return
        if (!message.isDirect && !message.isMention && prefs.current.groupsMentionsOnly) return
        val locked = isLocked(message.chat)
        val lockedName = getString(Res.string.chat_lock_notification_name)
        if (!prefs.current.notifiesFor(message.chat.network)) return
        val target = if (locked) {
            ChatTarget(message.chat, lockedName, isDirect = true)
        } else {
            // A mail's chat is named after its subject: the notification says who wrote, as a group's.
            ChatTarget(message.chat, message.chatName, message.isDirect && message.chat.network != NetworkKind.EMAIL)
        }
        val entry = entryFor(message.chat, target)
        entry.target = target
        if (!entry.ids.add(message.eventId)) return
        entry.newestMs = maxOf(entry.newestMs, message.timestampMs)
        val account = message.chat.accountId
        entry.chatIcon = if (locked) null else notifier.icon(account, message.chatAvatar) ?: entry.chatIcon
        val sender = if (locked) lockedName else message.senderName ?: message.senderId
        entry.lines.addLast(
            NotificationLine(
                text = if (locked) {
                    getString(Res.string.chat_lock_notification_text)
                } else {
                    notifier.messageText(message.body)
                },
                timestampMs = message.timestampMs.toLong(),
                senderName = sender,
                senderId = message.senderId,
                senderIcon = if (locked || message.isDirect) null else notifier.icon(account, message.senderAvatar),
                eventId = message.eventId,
            ),
        )
        while (entry.lines.size > MAX_LINES) entry.lines.removeFirst()
        // Still unread and not on screen after loading the pictures?
        if (shown[message.chat] !== entry || message.chat in visibleChats.value) return
        post(message.chat)
    }

    private suspend fun onReaction(reaction: IncomingReaction) {
        if (!prefs.current.notifiesFor(reaction.chat.network) || reaction.chat in visibleChats.value) return
        when (prefs.current.reactionNotifications) {
            ReactionNotifications.Off -> return
            ReactionNotifications.DirectOnly -> if (!reaction.isDirect) return
            ReactionNotifications.All -> Unit
        }
        val locked = isLocked(reaction.chat)
        val lockedName = getString(Res.string.chat_lock_notification_name)
        if (!prefs.current.notifiesFor(reaction.chat.network)) return
        val target = if (locked) {
            ChatTarget(reaction.chat, lockedName, isDirect = true)
        } else {
            ChatTarget(reaction.chat, reaction.chatName, reaction.isDirect)
        }
        val entry = entryFor(reaction.chat, target)
        entry.target = target
        if (!entry.reactionIds.add(reaction.reactionId)) return
        val account = reaction.chat.accountId
        entry.chatIcon = if (locked) null else notifier.icon(account, reaction.chatAvatar) ?: entry.chatIcon
        entry.lines.addLast(
            NotificationLine(
                text = if (locked) getString(Res.string.chat_lock_notification_text) else reactionText(reaction),
                timestampMs = reaction.timestampMs.toLong(),
                senderName = if (locked) lockedName else reaction.senderName ?: reaction.senderId,
                senderId = reaction.senderId,
                senderIcon = if (locked || reaction.isDirect) null else notifier.icon(account, reaction.senderAvatar),
                hiddenText = if (locked) null else getString(Res.string.notification_reaction_hidden),
            ),
        )
        while (entry.lines.size > MAX_LINES) entry.lines.removeFirst()
        if (shown[reaction.chat] !== entry || reaction.chat in visibleChats.value) return
        post(reaction.chat)
    }

    /** "Reacted 👍 to: “start of the message”". */
    private suspend fun reactionText(reaction: IncomingReaction): String {
        val key = reaction.key.take(MAX_KEY_CHARS)
        val text = reaction.body?.let { notifier.messageText(it).toString() }
            ?.replace('\n', ' ')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return getString(Res.string.notification_reaction_no_text, key)
        val excerpt = if (text.length > MAX_EXCERPT_CHARS) text.take(MAX_EXCERPT_CHARS).trimEnd() + "…" else text
        return getString(Res.string.notification_reaction, key, excerpt)
    }

    /**
     * Drops notifications of chats that were read (anywhere) or are gone. One of only reactions
     * stays: reactions don't make a chat unread. [watched]: the chat ids [chats] were read for (a
     * chat notified since isn't in them yet, and isn't gone). The list learns of a message a moment
     * after its notification: until then the chat still looks read, or isn't there if it's new.
     */
    private fun onChats(watched: Set<String>, chats: List<ChatSummary>) {
        val byRef = chats.associateBy { it.chat }
        for ((chat, entry) in shown.entries.toList()) {
            if (chat.id !in watched) continue
            val summary = byRef[chat]
            if (summary == null) {
                if (entry.listed || entry.restored) dismiss(chat)
                continue
            }
            entry.listed = true
            val behind = summary.lastActivityMs?.let { it < entry.newestMs } == true
            val read = !behind && summary.unreadCount == 0u && !summary.isMarkedUnread
            if (read && (entry.ids.isNotEmpty() || entry.restored)) dismiss(chat)
        }
    }

    private fun dismiss(chat: ChatRef) {
        val entry = forget(chat) ?: return
        notifier.cancelUnlessBubbled(entry.target)
    }

    /**
     * A notified message was deleted for everyone: it leaves the notification, which goes once
     * nothing is left in it (quietly updated otherwise).
     */
    private fun onRemoved(removed: RemovedMessage) {
        val entry = shown[removed.chat] ?: return
        if (!entry.ids.remove(removed.eventId)) return
        entry.lines.removeAll { it.eventId == removed.eventId }
        if (entry.ids.isEmpty() && entry.reactionIds.isEmpty()) {
            dismiss(removed.chat)
            return
        }
        heldPosts.remove(removed.chat)?.cancel()
        if (!prefs.current.notifiesFor(removed.chat.network) || removed.chat in visibleChats.value) return
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = entry.ids.size, silent = true, chatIcon = entry.chatIcon)
    }

    /** The user replied from the notification: show the reply, quietly, until the chat is read. */
    suspend fun onReplied(target: ChatTarget, text: String) = withContext(confined) {
        val entry = shown[target.chat]
        if (entry == null || !prefs.current.notifiesFor(target.chat.network)) {
            notifier.cancelUnlessBubbled(target)
            return@withContext
        }
        // An update held back would alert again after the reply; this one has its lines.
        heldPosts.remove(target.chat)?.cancel()
        entry.lines.addLast(
            NotificationLine(text, epochMillis(), senderName = null, senderId = "self"),
        )
        while (entry.lines.size > MAX_LINES) entry.lines.removeFirst()
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = 0, silent = true, chatIcon = entry.chatIcon)
    }

    /** Sending the reply failed: re-post as it was, so the reply field is usable again. */
    suspend fun onReplyFailed(target: ChatTarget) = withContext(confined) {
        val entry = shown[target.chat] ?: return@withContext
        if (!prefs.current.notifiesFor(target.chat.network)) return@withContext
        heldPosts.remove(target.chat)?.cancel()
        notifier.notifyMessages(entry.target, entry.lines.toList(), unreadCount = entry.ids.size, silent = true, chatIcon = entry.chatIcon)
    }

    /** The user marked the chat as read from the notification. */
    suspend fun onMarkedRead(target: ChatTarget) = withContext(confined) {
        forget(target.chat)
        notifier.cancelUnlessBubbled(target)
    }

    private companion object {
        const val MAX_LINES = 8
        const val MIN_POST_INTERVAL_MS = 1_000L
        const val MAX_EXCERPT_CHARS = 80
        const val MAX_KEY_CHARS = 32
    }
}

/** Messages deleted for everyone, from every account. */
private fun EstuaryCore.removedMessages(): Flow<RemovedMessage> = callbackFlow {
    val handle = subscribeRemoved(object : RemovedMessageListener {
        override fun onRemoved(message: RemovedMessage) {
            trySend(message)
        }
    })
    awaitClose { handle.cancel(); handle.close() }
}

/** New reactions of others to the user's messages, from every account. */
private fun EstuaryCore.incomingReactions(): Flow<IncomingReaction> = callbackFlow {
    val handle = subscribeIncomingReactions(object : IncomingReactionListener {
        override fun onReaction(reaction: IncomingReaction) {
            trySend(reaction)
        }
    })
    awaitClose { handle.cancel(); handle.close() }
}
