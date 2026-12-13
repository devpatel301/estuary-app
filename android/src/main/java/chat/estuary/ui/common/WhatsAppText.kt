package chat.estuary.ui.common

import android.content.res.Resources
import chat.estuary.R
import chat.estuary.core.MediaKind

/**
 * Words for WhatsApp's placeholders: the core shows view-once messages that can't be opened here,
 * and messages of kinds Estuary can't show ("Unsupported message: Group invite"), as
 * `MessageBody.Unsupported` of these event types. `null` for any other type.
 */
fun Resources.whatsAppPlaceholder(eventType: String): String? = when (eventType) {
    "view_once_unavailable" -> getString(R.string.wa_view_once_unavailable)
    "view_once_opened" -> getString(R.string.wa_view_once_opened)
    "view_once_photo" -> getString(R.string.wa_view_once_photo)
    "view_once_video" -> getString(R.string.wa_view_once_video)
    "view_once_voice" -> getString(R.string.wa_view_once_voice)
    "view_once" -> getString(R.string.wa_view_once_message)
    "unavailable" -> getString(R.string.wa_unavailable)
    else -> unsupportedKinds[eventType]?.let { getString(R.string.wa_unsupported, getString(it)) }
}

/** The kinds of WhatsApp message the core marks as unsupported (see `convert::unsupported_kind`). */
private val unsupportedKinds = mapOf(
    "call" to R.string.wa_kind_call,
    "chat" to R.string.wa_kind_chat,
    "group_invite" to R.string.wa_kind_group_invite,
    "event" to R.string.wa_kind_event,
    "buttons" to R.string.wa_kind_buttons,
    "list" to R.string.wa_kind_list,
    "template" to R.string.wa_kind_template,
    "interactive" to R.string.wa_kind_interactive,
    "product" to R.string.wa_kind_product,
    "order" to R.string.wa_kind_order,
    "invoice" to R.string.wa_kind_invoice,
    "channel_invite" to R.string.wa_kind_channel_invite,
    "scheduled_call" to R.string.wa_kind_scheduled_call,
    "request_phone_number" to R.string.wa_kind_request_phone_number,
    "request_location" to R.string.wa_kind_request_location,
    "sticker_pack" to R.string.wa_kind_sticker_pack,
    "lottie_sticker" to R.string.wa_kind_lottie_sticker,
    "music" to R.string.wa_kind_music,
    "ai_message" to R.string.wa_kind_ai_message,
    "poll" to R.string.wa_kind_poll,
    "question" to R.string.wa_kind_question,
    "status_mention" to R.string.wa_kind_status_mention,
    "status_reply" to R.string.wa_kind_status_reply,
    "status" to R.string.wa_kind_status,
    "group_status" to R.string.wa_kind_group_status,
    "scheduled_message" to R.string.wa_kind_scheduled_message,
    "instant_photo" to R.string.wa_kind_instant_photo,
    "instant_video" to R.string.wa_kind_instant_video,
)

/** "View once photo" for view-once media (`MediaInfo.viewOnce`) of [kind]. */
fun Resources.viewOnceLabel(kind: MediaKind): String = getString(
    when (kind) {
        MediaKind.IMAGE -> R.string.wa_view_once_photo
        MediaKind.VIDEO -> R.string.wa_view_once_video
        MediaKind.AUDIO -> R.string.wa_view_once_voice
        else -> R.string.wa_view_once_message
    },
)
