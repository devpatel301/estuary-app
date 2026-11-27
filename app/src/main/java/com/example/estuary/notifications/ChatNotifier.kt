package com.example.estuary.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.content.LocusIdCompat
import com.example.estuary.R

/** One message line of a conversation notification. */
data class NotificationLine(
    val text: String,
    val timestampMs: Long,
    /** `null` for messages sent by the user. */
    val senderName: String?,
    /** Stable id of the sender, for their avatar color and person key. */
    val senderId: String,
)

/** What happened when the user asked to open a chat as a bubble. */
enum class BubbleResult {
    /** The bubble opens. */
    Shown,

    /** Posted, but Android only bubbles it once the user allows bubbles for this conversation. */
    NeedsConversationApproval,

    /** Notifications or bubbles are switched off for the app; the user has to allow them first. */
    Blocked,
}

/**
 * Conversation notifications: MessagingStyle, backed by a long-lived conversation shortcut, with
 * bubble metadata so any chat can float as a bubble.
 */
class ChatNotifier(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)
    private val platform = context.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        val messages = NotificationChannel(
            CHANNEL_MESSAGES,
            context.getString(R.string.notification_channel_messages),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notification_channel_messages_description)
            setAllowBubbles(true)
        }
        val connection = NotificationChannel(
            CHANNEL_CONNECTION,
            context.getString(R.string.notification_channel_connection),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_connection_description)
            setShowBadge(false)
        }
        platform.createNotificationChannels(listOf(messages, connection))
    }

    /** Shows (or updates) the notification for new messages in a chat. */
    fun notifyMessages(target: ChatTarget, lines: List<NotificationLine>, unreadCount: Int) {
        post(target, lines, unreadCount, openBubble = false)
    }

    fun cancel(target: ChatTarget) {
        manager.cancel(target.key, NOTIFICATION_ID)
    }

    /** Cancels the chat's notification, unless it backs a bubble (cancelling would close it). */
    fun cancelUnlessBubbled(target: ChatTarget) {
        val bubbled = platform.activeNotifications.any {
            it.tag == target.key && it.notification.flags and android.app.Notification.FLAG_BUBBLE != 0
        }
        if (!bubbled) cancel(target)
    }

    /**
     * Opens the chat as a bubble right away (only works while the app is in the foreground).
     * [lines] are shown if the bubble collapses into a notification.
     */
    fun openBubble(target: ChatTarget, lines: List<NotificationLine>): BubbleResult {
        if (!canPost() || platform.bubblePreference == NotificationManager.BUBBLE_PREFERENCE_NONE ||
            platform.getNotificationChannel(CHANNEL_MESSAGES)?.canBubble() == false
        ) {
            return BubbleResult.Blocked
        }
        post(target, lines, unreadCount = 0, openBubble = true)
        val conversation = platform.getNotificationChannel(CHANNEL_MESSAGES, target.key)
        val allowed = when (platform.bubblePreference) {
            NotificationManager.BUBBLE_PREFERENCE_ALL -> conversation?.canBubble() != false
            // "Selected conversations": only a conversation the user has bubbled before.
            else -> conversation?.conversationId != null && conversation.canBubble()
        }
        return if (allowed) BubbleResult.Shown else BubbleResult.NeedsConversationApproval
    }

    private fun canPost(): Boolean =
        manager.areNotificationsEnabled() &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun post(target: ChatTarget, lines: List<NotificationLine>, unreadCount: Int, openBubble: Boolean) {
        if (!canPost()) return
        val chatIcon = avatarIcon(target.name, target.chat.id)
        val shortcut = target.pushShortcut(context, chatIcon)

        val me = Person.Builder()
            .setName(context.getString(R.string.notification_you))
            .setKey(SELF_KEY)
            .build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(if (target.isDirect) null else target.name)
            .setGroupConversation(!target.isDirect)
        for (line in lines) {
            val sender = line.senderName?.let { name ->
                if (target.isDirect) {
                    target.person(chatIcon)
                } else {
                    Person.Builder()
                        .setName(name)
                        .setKey(line.senderId)
                        .setIcon(avatarIcon(name, line.senderId))
                        .build()
                }
            }
            style.addMessage(line.text, line.timestampMs, sender)
        }

        val bubble = NotificationCompat.BubbleMetadata.Builder(
            PendingIntent.getActivity(
                context,
                target.key.hashCode(),
                target.bubbleIntent(context),
                // Bubbles require a mutable intent: the system adds the bubble's state to it.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            ),
            chatIcon,
        )
            .setDesiredHeightResId(R.dimen.bubble_height)
            .setAutoExpandBubble(openBubble)
            .setSuppressNotification(openBubble)
            .build()

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(style)
            .setShortcutInfo(shortcut)
            .setLocusId(LocusIdCompat(target.key))
            .setBubbleMetadata(bubble)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    target.key.hashCode(),
                    target.openIntent(context),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setAutoCancel(true)
            .setNumber(unreadCount)
            .setOnlyAlertOnce(openBubble)
            .setSilent(openBubble)
            .apply { lines.lastOrNull()?.let { setWhen(it.timestampMs) } }
            .build()
        try {
            manager.notify(target.key, NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // The permission was revoked between the check and the call.
        }
    }

    companion object {
        /** The foreground service's ongoing notification. */
        const val CHANNEL_CONNECTION = "connection"
        private const val CHANNEL_MESSAGES = "messages"
        private const val NOTIFICATION_ID = 1
        private const val SELF_KEY = "self"
    }
}
