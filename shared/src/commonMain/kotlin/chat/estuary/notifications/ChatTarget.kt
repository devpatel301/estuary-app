package chat.estuary.notifications

import chat.estuary.core.ChatRef

/**
 * A chat as seen from outside the app's navigation: notifications, conversation shortcuts and
 * bubbles open chats through this.
 */
data class ChatTarget(val chat: ChatRef, val name: String, val isDirect: Boolean) {

    /** Shortcut id, locus id and notification tag of the conversation. */
    val key: String get() = "${chat.accountId}/${chat.id}"

    /** Each platform adds its own readers and writers (Android: intents, notification extras). */
    companion object
}
