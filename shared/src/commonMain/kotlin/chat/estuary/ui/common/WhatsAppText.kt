package chat.estuary.ui.common

import chat.estuary.core.MediaKind
import chat.estuary.resources.*
import org.jetbrains.compose.resources.StringResource

/**
 * Words for WhatsApp's placeholders: the core shows view-once messages that can't be opened here,
 * and messages of kinds Estuary can't show ("Unsupported message: Group invite"), as
 * `MessageBody.Unsupported` of these event types. `null` for any other type.
 */
fun whatsAppPlaceholder(eventType: String): UiText? = when (eventType) {
    "view_once_unavailable" -> Res.string.wa_view_once_unavailable.with()
    "view_once_opened" -> Res.string.wa_view_once_opened.with()
    "view_once_photo" -> Res.string.wa_view_once_photo.with()
    "view_once_video" -> Res.string.wa_view_once_video.with()
    "view_once_voice" -> Res.string.wa_view_once_voice.with()
    "view_once" -> Res.string.wa_view_once_message.with()
    "unavailable" -> Res.string.wa_unavailable.with()
    else -> unsupportedKinds[eventType]?.let { Res.string.wa_unsupported.with(it.with()) }
}

/** The kinds of WhatsApp message the core marks as unsupported (see `convert::unsupported_kind`). */
private val unsupportedKinds: Map<String, StringResource> = mapOf(
    "call" to Res.string.wa_kind_call,
    "chat" to Res.string.wa_kind_chat,
    "group_invite" to Res.string.wa_kind_group_invite,
    "event" to Res.string.wa_kind_event,
    "buttons" to Res.string.wa_kind_buttons,
    "list" to Res.string.wa_kind_list,
    "template" to Res.string.wa_kind_template,
    "interactive" to Res.string.wa_kind_interactive,
    "product" to Res.string.wa_kind_product,
    "order" to Res.string.wa_kind_order,
    "invoice" to Res.string.wa_kind_invoice,
    "channel_invite" to Res.string.wa_kind_channel_invite,
    "scheduled_call" to Res.string.wa_kind_scheduled_call,
    "request_phone_number" to Res.string.wa_kind_request_phone_number,
    "request_location" to Res.string.wa_kind_request_location,
    "sticker_pack" to Res.string.wa_kind_sticker_pack,
    "lottie_sticker" to Res.string.wa_kind_lottie_sticker,
    "music" to Res.string.wa_kind_music,
    "ai_message" to Res.string.wa_kind_ai_message,
    "poll" to Res.string.wa_kind_poll,
    "question" to Res.string.wa_kind_question,
    "status_mention" to Res.string.wa_kind_status_mention,
    "status_reply" to Res.string.wa_kind_status_reply,
    "status" to Res.string.wa_kind_status,
    "group_status" to Res.string.wa_kind_group_status,
    "scheduled_message" to Res.string.wa_kind_scheduled_message,
    "instant_photo" to Res.string.wa_kind_instant_photo,
    "instant_video" to Res.string.wa_kind_instant_video,
)

/** "View once photo" for view-once media (`MediaInfo.viewOnce`) of [kind]. */
fun viewOnceLabelText(kind: MediaKind): UiText = when (kind) {
    MediaKind.IMAGE -> Res.string.wa_view_once_photo
    MediaKind.VIDEO -> Res.string.wa_view_once_video
    MediaKind.AUDIO -> Res.string.wa_view_once_voice
    else -> Res.string.wa_view_once_message
}.with()
