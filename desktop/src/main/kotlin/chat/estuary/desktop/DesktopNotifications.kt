package chat.estuary.desktop

import chat.estuary.core.MessageBody
import chat.estuary.notifications.ChatNotifications
import chat.estuary.notifications.ChatTarget
import chat.estuary.notifications.NotificationLine
import chat.estuary.notifications.plainNotificationText
import chat.estuary.prefs.AppPrefsStore
import chat.estuary.resources.Res
import chat.estuary.resources.prefs_notification_hidden_text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString

/** A toast to show: [title] over [text]. */
data class Toast(val title: String, val text: String)

/**
 * Message notifications on the desktop: the system's toasts through the tray icon (the action
 * center on Windows). A toast can't be updated or taken back, so each alerting update is a new one
 * with the chat's latest message, and quiet updates show nothing. Clicking the tray icon or a
 * toast opens the latest chat notified that's still unread ([takeLatest]).
 *
 * Plain text and no pictures: AWT's toasts have neither.
 */
internal class DesktopNotifications(
    private val scope: CoroutineScope,
    private val prefs: AppPrefsStore,
) : ChatNotifications<Nothing> {

    private val _toasts = Channel<Toast>(Channel.BUFFERED)

    /** Toasts for the tray to show. */
    val toasts: Flow<Toast> = _toasts.receiveAsFlow()

    /** The chats notified and not read since, latest last. */
    private val unread = MutableStateFlow<List<ChatTarget>>(emptyList())

    /** A toast of its own (a missed call, say). */
    fun toast(title: String, text: String) {
        _toasts.trySend(Toast(title, text))
    }

    /** The latest chat notified that's still unread, if any (taken: the next click opens the one before). */
    fun takeLatest(): ChatTarget? {
        var taken: ChatTarget? = null
        unread.update { chats -> taken = chats.lastOrNull(); chats.dropLast(1) }
        return taken
    }

    override suspend fun icon(accountId: String, avatarUrl: String?): Nothing? = null

    override suspend fun messageText(body: MessageBody): CharSequence = plainNotificationText(body)

    override fun notifyMessages(
        target: ChatTarget,
        lines: List<NotificationLine<Nothing>>,
        unreadCount: Int,
        silent: Boolean,
        chatIcon: Nothing?,
    ) {
        if (silent) return
        val line = lines.lastOrNull() ?: return
        unread.update { chats -> chats.filter { it.chat != target.chat } + target }
        scope.launch {
            // Settings › Preferences › Hide message text: who wrote, not what.
            val text = if (prefs.current.hideNotificationText) {
                line.hiddenText ?: getString(Res.string.prefs_notification_hidden_text)
            } else {
                line.text
            }
            val sender = line.senderName?.takeIf { !target.isDirect }
            _toasts.send(Toast(target.name, if (sender != null) "$sender: $text" else text.toString()))
        }
    }

    override fun cancelUnlessBubbled(target: ChatTarget) {
        unread.update { chats -> chats.filter { it.chat != target.chat } }
    }

    // Toasts don't outlive the app's tray icon.
    override fun posted(): List<ChatTarget> = emptyList()
}
