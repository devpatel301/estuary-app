package com.example.estuary.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.example.estuary.R
import com.example.estuary.core.EventContent
import com.example.estuary.core.MediaKind
import com.example.estuary.core.MembershipChange
import com.example.estuary.core.MessageBody
import com.example.estuary.core.StateChange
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
fun messageBodyText(body: MessageBody): String = when (body) {
    is MessageBody.Text -> body.text
    is MessageBody.Emote -> body.text
    is MessageBody.Notice -> body.text
    is MessageBody.Media -> mediaLabel(body.kind).let { label ->
        if (body.caption.isBlank() || body.kind == MediaKind.STICKER) label else "$label · ${body.caption}"
    }
    is MessageBody.Poll -> stringResource(R.string.content_poll, body.question)
    is MessageBody.Redacted -> stringResource(R.string.content_redacted)
    is MessageBody.UnableToDecrypt -> stringResource(R.string.content_unable_to_decrypt)
    is MessageBody.Unsupported -> stringResource(R.string.content_unsupported)
}

@Composable
fun mediaLabel(kind: MediaKind): String = stringResource(
    when (kind) {
        MediaKind.IMAGE -> R.string.media_image
        MediaKind.VIDEO -> R.string.media_video
        MediaKind.AUDIO -> R.string.media_audio
        MediaKind.FILE -> R.string.media_file
        MediaKind.STICKER -> R.string.media_sticker
        MediaKind.LOCATION -> R.string.media_location
    },
)

@Composable
fun eventContentText(content: EventContent): String = when (content) {
    is EventContent.Message -> messageBodyText(content.body)
    is EventContent.State -> stateChangeText(content.change)
}

@Composable
fun stateChangeText(change: StateChange): String = when (change) {
    is StateChange.Membership -> stringResource(
        when (change.change) {
            MembershipChange.JOINED -> R.string.state_joined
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
        ?.let { stringResource(R.string.state_display_name_changed, change.user, it) }
        ?: stringResource(R.string.state_display_name_removed, change.user)
    is StateChange.AvatarChanged -> stringResource(R.string.state_avatar_changed, change.user)
    is StateChange.RoomCreated -> stringResource(R.string.state_room_created)
    is StateChange.RoomNameChanged -> change.name
        ?.let { stringResource(R.string.state_room_name_changed, it) }
        ?: stringResource(R.string.state_room_name_removed)
    is StateChange.RoomTopicChanged -> change.topic
        ?.let { stringResource(R.string.state_room_topic_changed, it) }
        ?: stringResource(R.string.state_room_topic_removed)
    is StateChange.RoomAvatarChanged -> stringResource(R.string.state_room_avatar_changed)
    is StateChange.EncryptionEnabled -> stringResource(R.string.state_encryption_enabled)
    is StateChange.Call -> stringResource(R.string.state_call)
    is StateChange.Other -> stringResource(R.string.state_other, change.eventType)
}
