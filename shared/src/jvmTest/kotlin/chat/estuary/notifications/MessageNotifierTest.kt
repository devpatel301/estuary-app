package chat.estuary.notifications

import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.EstuaryCore
import chat.estuary.core.InboxListener
import chat.estuary.core.InboxPage
import chat.estuary.core.InboxQuery
import chat.estuary.core.IncomingMessage
import chat.estuary.core.IncomingMessageListener
import chat.estuary.core.IncomingReactionListener
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.core.NoHandle
import chat.estuary.core.RemovedMessageListener
import chat.estuary.core.TaskHandle
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.prefs.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageNotifierTest {

    private val chat = ChatRef("account", NetworkKind.WHATS_APP, "chat")
    private val scope = CoroutineScope(Dispatchers.Default)
    private val core = FakeCore()

    /** The chats whose notification is up. */
    private val up = MutableStateFlow<Set<ChatRef>>(emptySet())

    private val notifications = object : ChatNotifications<Any> {
        override suspend fun icon(accountId: String, avatarUrl: String?): Any? = null
        override suspend fun messageText(body: MessageBody): CharSequence = "text"
        override fun notifyMessages(target: ChatTarget, lines: List<NotificationLine<Any>>, unreadCount: Int, silent: Boolean, chatIcon: Any?) {
            up.value += target.chat
        }

        override fun cancelUnlessBubbled(target: ChatTarget) {
            up.value -= target.chat
        }

        override fun posted(): List<ChatTarget> = emptyList()
    }

    @After
    fun stop() = scope.cancel()

    @Test
    fun aMessageStaysWhileTheChatListIsBehind() = check(before = listOf(summary(at = 1_000u, unread = 0u)))

    @Test
    fun theFirstMessageOfANewChatStays() = check(before = emptyList())

    /** [before]: the chat list when the message arrives. It learns of the message later. */
    private fun check(before: List<ChatSummary>) = runBlocking {
        core.inbox(before)
        MessageNotifier(core, notifications, MutableStateFlow(emptySet()), AppPrefsStore(NoStore)).start(scope)
        withTimeout(5_000) { core.incoming.first { it != null } }!!.onMessage(message(at = 2_000u))
        withTimeout(5_000) { core.listener.first { it != null } }
        delay(200)
        assertEquals(setOf(chat), up.value)
        core.inbox(listOf(summary(at = 2_000u, unread = 1u)))
        delay(200)
        assertEquals(setOf(chat), up.value)
        // Read on another device.
        core.inbox(listOf(summary(at = 2_000u, unread = 0u)))
        withTimeout(5_000) { up.first { it.isEmpty() } }
        Unit
    }

    private fun message(at: ULong) =
        IncomingMessage(chat, "Name", null, true, "event", "sender", "Name", null, MessageBody.Text("text", null), at, false)

    private fun summary(at: ULong, unread: UInt) = ChatSummary(
        chat = chat,
        name = "Name",
        avatarUrl = null,
        isDirect = true,
        lastActivityMs = at,
        unreadCount = unread,
        mentionCount = 0u,
        isMarkedUnread = false,
        isFavourite = false,
        isLowPriority = false,
        isMuted = false,
        preview = null,
        invite = null,
    )

    private object NoStore : KeyValueStore {
        override fun contains(key: String) = false
        override fun getBoolean(key: String, default: Boolean) = default
        override fun getInt(key: String, default: Int) = default
        override fun getFloat(key: String, default: Float) = default
        override fun getString(key: String): String? = null
        override fun getStringSet(key: String): Set<String>? = null
        override fun allStrings(): Map<String, String> = emptyMap()
        override fun keys(): Set<String> = emptySet()
        override fun edit(changes: KeyValueStore.Editor.() -> Unit) = Unit
    }

    private class FakeCore : CoreHolder {
        val incoming = MutableStateFlow<IncomingMessageListener?>(null)
        val listener = MutableStateFlow<InboxListener?>(null)
        private var page = InboxPage(emptyList(), 0u)

        fun inbox(chats: List<ChatSummary>) {
            page = InboxPage(chats, chats.size.toUInt())
            listener.value?.onInbox(page)
        }

        private fun handle() = object : TaskHandle(NoHandle) {
            override fun cancel() = Unit
            override fun close() = Unit
        }

        private val core = object : EstuaryCore(NoHandle) {
            override fun subscribeIncoming(listener: IncomingMessageListener): TaskHandle = handle().also { incoming.value = listener }
            override fun subscribeIncomingReactions(listener: IncomingReactionListener): TaskHandle = handle()
            override fun subscribeRemoved(listener: RemovedMessageListener): TaskHandle = handle()
            override fun subscribeInbox(query: InboxQuery, limit: UInt, listener: InboxListener): TaskHandle = handle().also {
                this@FakeCore.listener.value = listener
                listener.onInbox(page)
            }
        }

        override suspend fun get(): EstuaryCore = core
        override val state: StateFlow<CoreState> = MutableStateFlow(CoreState.Running(emptyList()))
        override val pendingOAuthRedirect: StateFlow<String?> = MutableStateFlow(null)
        override fun deliverOAuthRedirect(url: String) = Unit
        override fun consumeOAuthRedirect(): String? = null
    }
}
