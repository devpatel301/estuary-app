package chat.estuary.notifications

import android.content.Intent
import android.provider.Settings
import chat.estuary.EstuaryApplication

/** [ChatWindows] on Android: conversation bubbles through [ChatNotifier]. */
class AndroidChatWindows(private val app: EstuaryApplication) : ChatWindows {
    override val available = true

    override suspend fun open(target: ChatTarget, avatarUrl: String?): ChatWindowResult {
        val icon = app.notifier.icons.icon(target.chat.accountId, avatarUrl)
        return when (app.notifier.openBubble(target, emptyList(), icon)) {
            BubbleResult.Shown -> ChatWindowResult.Shown
            BubbleResult.NeedsConversationApproval -> ChatWindowResult.NeedsApproval
            BubbleResult.Blocked -> {
                app.platform.foreground.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_BUBBLE_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                ChatWindowResult.Blocked
            }
        }
    }

    override fun clearNotification(target: ChatTarget) = app.notifier.cancelUnlessBubbled(target)
}
