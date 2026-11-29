package chat.estuary.ui.common

import android.content.res.Resources
import chat.estuary.R
import chat.estuary.core.MediaKind

/**
 * Words for WhatsApp's view-once placeholders: the core shows view-once messages that can't be
 * opened here as `MessageBody.Unsupported` of these event types. `null` for any other type.
 */
fun Resources.whatsAppPlaceholder(eventType: String): String? = when (eventType) {
    "view_once_unavailable" -> getString(R.string.wa_view_once_unavailable)
    "view_once_opened" -> getString(R.string.wa_view_once_opened)
    "view_once_photo" -> getString(R.string.wa_view_once_photo)
    "view_once_video" -> getString(R.string.wa_view_once_video)
    "view_once_voice" -> getString(R.string.wa_view_once_voice)
    "view_once" -> getString(R.string.wa_view_once_message)
    else -> null
}

/** "View once photo" for view-once media (`MediaInfo.viewOnce`) of [kind]. */
fun Resources.viewOnceLabel(kind: MediaKind): String = getString(
    when (kind) {
        MediaKind.IMAGE -> R.string.wa_view_once_photo
        MediaKind.VIDEO -> R.string.wa_view_once_video
        MediaKind.AUDIO -> R.string.wa_view_once_voice
        else -> R.string.wa_view_once_message
    },
)
