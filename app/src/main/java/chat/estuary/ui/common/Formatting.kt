package chat.estuary.ui.common

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import chat.estuary.R
import chat.estuary.core.CallOutcome
import chat.estuary.core.EventContent
import chat.estuary.core.MediaKind
import chat.estuary.core.MembershipChange
import chat.estuary.core.MessageBody
import chat.estuary.core.StateChange
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

private val timeFormatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val dateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
private val longDateFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)

private fun ULong.toLocalDateTime() =
    Instant.ofEpochMilli(toLong()).atZone(ZoneId.systemDefault())

/** Time of day, e.g. "14:05". */
fun formatTime(epochMs: ULong): String = epochMs.toLocalDateTime().format(timeFormatter)

/** Inbox timestamp: time today, weekday within a week, short date otherwise. */
fun formatChatTimestamp(epochMs: ULong, today: LocalDate = LocalDate.now()): String {
    val dateTime = epochMs.toLocalDateTime()
    val date = dateTime.toLocalDate()
    val days = ChronoUnit.DAYS.between(date, today)
    return when {
        days == 0L -> dateTime.format(timeFormatter)
        days in 1..6 -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        else -> date.format(dateFormatter)
    }
}

/** Date divider text, e.g. "Today", "Yesterday", "28 November 2026". */
@Composable
fun formatDateDivider(epochMs: ULong): String {
    val date = epochMs.toLocalDateTime().toLocalDate()
    return when (ChronoUnit.DAYS.between(date, LocalDate.now())) {
        0L -> stringResource(R.string.date_today)
        1L -> stringResource(R.string.date_yesterday)
        else -> date.format(longDateFormatter)
    }
}

/** One-line text for message content, used by inbox previews and bubble fallbacks. */
@Composable
fun messageBodyText(body: MessageBody): String = LocalResources.current.messageBodyText(body)

/** [isOwn]: the user's (a call they made reads differently from one they got). */
@Composable
fun eventContentText(content: EventContent, isOwn: Boolean = false): String =
    LocalResources.current.eventContentText(content, isOwn)

@Composable
fun stateChangeText(change: StateChange, isOwn: Boolean = false): String =
    LocalResources.current.stateChangeText(change, isOwn)

// Plain (non-Compose) versions, also used for notifications.

fun Resources.messageBodyText(body: MessageBody): String = when (body) {
    is MessageBody.Text -> body.text
    is MessageBody.Emote -> body.text
    is MessageBody.Notice -> body.text
    is MessageBody.Media -> if (body.media?.viewOnce == true) viewOnceLabel(body.kind) else mediaLabel(body.kind).let { label ->
        val text = body.caption.ifBlank { if (body.kind == MediaKind.FILE) body.media?.filename.orEmpty() else "" }
        when {
            body.media?.isVoice == true -> getString(R.string.media_voice)
            text.isBlank() || body.kind == MediaKind.STICKER -> label
            else -> "$label · $text"
        }
    }
    is MessageBody.Poll -> getString(R.string.content_poll, body.question)
    is MessageBody.Location -> body.description?.lines()?.firstOrNull()?.takeIf { it.isNotBlank() }
        ?.let { getString(R.string.content_location_named, it) }
        ?: getString(R.string.content_location)
    is MessageBody.Contact -> getString(R.string.content_contact, body.contacts.joinToString(", ") { it.name })
    is MessageBody.StickerPack -> getString(R.string.content_sticker_pack, body.name)
    is MessageBody.Redacted -> getString(R.string.content_redacted)
    is MessageBody.UnableToDecrypt -> getString(R.string.content_unable_to_decrypt)
    is MessageBody.Unsupported -> whatsAppPlaceholder(body.eventType) ?: getString(R.string.content_unsupported)
    is MessageBody.Event -> getString(R.string.content_event, body.event.name)
}

fun Resources.mediaLabel(kind: MediaKind): String = getString(
    when (kind) {
        MediaKind.IMAGE -> R.string.media_image
        MediaKind.VIDEO -> R.string.media_video
        MediaKind.AUDIO -> R.string.media_audio
        MediaKind.FILE -> R.string.media_file
        MediaKind.STICKER -> R.string.media_sticker
        MediaKind.LOCATION -> R.string.media_location
    },
)

fun Resources.eventContentText(content: EventContent, isOwn: Boolean = false): String = when (content) {
    is EventContent.Message -> messageBodyText(content.body)
    is EventContent.State -> stateChangeText(content.change, isOwn)
}

fun Resources.stateChangeText(change: StateChange, isOwn: Boolean = false): String = when (change) {
    is StateChange.Membership -> getString(
        when (change.change) {
            MembershipChange.JOINED -> R.string.state_joined
            MembershipChange.ADDED -> R.string.state_added
            MembershipChange.LEFT -> R.string.state_left
            MembershipChange.INVITED -> R.string.state_invited
            MembershipChange.INVITATION_ACCEPTED -> R.string.state_invitation_accepted
            MembershipChange.INVITATION_REJECTED -> R.string.state_invitation_rejected
            MembershipChange.INVITATION_REVOKED -> R.string.state_invitation_revoked
            MembershipChange.KICKED -> R.string.state_kicked
            MembershipChange.BANNED -> R.string.state_banned
            MembershipChange.UNBANNED -> R.string.state_unbanned
            MembershipChange.KNOCKED -> R.string.state_knocked
            MembershipChange.OTHER -> R.string.state_membership_other
        },
        change.user,
    )
    is StateChange.DisplayNameChanged -> change.newName
        ?.let { getString(R.string.state_display_name_changed, change.user, it) }
        ?: getString(R.string.state_display_name_removed, change.user)
    is StateChange.AvatarChanged -> getString(R.string.state_avatar_changed, change.user)
    is StateChange.AdminChanged -> getString(
        if (change.admin) R.string.state_admin_added else R.string.state_admin_removed,
        change.user,
    )
    is StateChange.RoomCreated -> getString(R.string.state_room_created)
    is StateChange.RoomNameChanged -> change.name
        ?.let { getString(R.string.state_room_name_changed, it) }
        ?: getString(R.string.state_room_name_removed)
    is StateChange.RoomTopicChanged -> change.topic
        ?.let { getString(R.string.state_room_topic_changed, it) }
        ?: getString(R.string.state_room_topic_removed)
    is StateChange.RoomAvatarChanged -> getString(R.string.state_room_avatar_changed)
    is StateChange.EncryptionEnabled -> getString(R.string.state_encryption_enabled)
    is StateChange.Call -> getString(R.string.state_call)
    is StateChange.CallLog -> callText(change, isOwn)
    is StateChange.Other -> getString(R.string.state_other, change.eventType)
}

/**
 * A call in a chat: "Missed voice call", "Voice call · 2:31", "Video call · No answer", …
 * [isOwn]: the user made it.
 */
fun Resources.callText(call: StateChange.CallLog, isOwn: Boolean): String {
    val kind = getString(if (call.video) R.string.call_log_video else R.string.call_log_voice)
    fun with(detail: String) = getString(R.string.call_log_detail, kind, detail)
    return when (call.outcome) {
        CallOutcome.STARTED -> getString(if (call.video) R.string.call_log_started_video else R.string.call_log_started_voice)
        CallOutcome.ANSWERED -> call.durationSecs?.let { with(callDuration(it.toLong())) } ?: kind
        CallOutcome.ANSWERED_ELSEWHERE -> with(getString(R.string.call_log_elsewhere))
        CallOutcome.MISSED -> if (isOwn) {
            with(getString(R.string.call_log_no_answer))
        } else {
            getString(if (call.video) R.string.call_log_missed_video else R.string.call_log_missed_voice)
        }
        CallOutcome.DECLINED -> with(getString(R.string.call_log_declined))
        CallOutcome.FAILED -> with(getString(R.string.call_log_failed))
    }
}

/** "0:45", "2:31", "1:02:03". */
fun callDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
