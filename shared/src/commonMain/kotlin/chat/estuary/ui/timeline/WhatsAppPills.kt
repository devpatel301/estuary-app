package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.app.AppServices
import chat.estuary.platform.toast
import chat.estuary.resources.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import chat.estuary.core.ChatRef
import chat.estuary.core.NetworkKind
import chat.estuary.notifications.ChatTarget

/**
 * A WhatsApp person or group a message mentions, as the core marks it in the message's HTML: an
 * `<a data-wa-mention="<jid>">@Name</a>` (see the core's `whatsapp/mentions.rs`).
 */
data class WhatsAppMention(
    /** The person's phone-number JID (else their LID), or the group's JID. */
    val jid: String,
    val name: String,
    /** A group that is one of the user's chats, so it can be opened. */
    val isChat: Boolean,
) {
    val isGroup: Boolean get() = jid.endsWith("@g.us")

    /** Its pill: the name, after the person's or group's picture. */
    fun pill(): Pill = Pill(PillLink.WhatsApp(this), name, name, jid, jid)
}

/** The person whose profile a message's mention pill opened, while it is shown. */
class WhatsAppMentionState {
    var person by mutableStateOf<WhatsAppMention?>(null)
}

/**
 * Opens what a mention pill points at, like Matrix pills: a person's profile (from which their
 * direct chat opens), or the group. A group the user isn't in can't be opened from here.
 */
fun openWhatsAppMention(app: AppServices, chat: ChatRef, mention: WhatsAppMention, state: WhatsAppMentionState) {
    when {
        !mention.isGroup -> state.person = mention
        mention.isChat -> app.requestOpenChat(
            ChatTarget(ChatRef(chat.accountId, NetworkKind.WHATS_APP, mention.jid), mention.name, isDirect = false),
        )
        else -> app.platform.toast(Res.string.wa_mention_not_in_group)
    }
}

/** The profile of the person a mention pill opened, if any. */
@Composable
fun WhatsAppMentionSheet(chat: ChatRef, state: WhatsAppMentionState) {
    val person = state.person ?: return
    UserProfileSheet(chat, person.jid, person.name, person.jid, onDismiss = { state.person = null })
}
