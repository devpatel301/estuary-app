//! Conversions from matrix-sdk(-ui) types to the unified API types.

use std::{collections::HashMap, sync::Arc};

use matrix_sdk::ruma::{
    MilliSecondsSinceUnixEpoch, OwnedUserId, UserId,
    events::{StateEventContentChange, room::message::MessageType},
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    timeline::{
        AnyOtherStateEventContentChange, EventSendState, EventTimelineItem, InReplyToDetails,
        MemberProfileChange, MembershipChange as SdkMembershipChange, MsgLikeKind, OtherState,
        Profile, RoomMembershipChange, TimelineDetails, TimelineItem as SdkTimelineItem,
        TimelineItemContent as SdkContent, TimelineItemKind, VirtualTimelineItem,
    },
};

use crate::api::types::{
    EventContent, MediaKind, MembershipChange, MessageBody, ReadReceipt, ReplyPreview, SendState,
    StateChange, TimelineDiff, TimelineEvent, TimelineItem, TimelineItemContent,
};

pub(super) fn millis(timestamp: MilliSecondsSinceUnixEpoch) -> u64 {
    timestamp.get().into()
}

pub(super) fn display_name(profile: &TimelineDetails<Profile>) -> Option<String> {
    match profile {
        TimelineDetails::Ready(profile) => profile.display_name.clone(),
        _ => None,
    }
}

fn index(i: usize) -> u32 {
    u32::try_from(i).unwrap_or(u32::MAX)
}

/// Display names of people, for read receipts.
pub(super) type Names = HashMap<OwnedUserId, String>;

pub(super) fn timeline_diff(
    diff: VectorDiff<Arc<SdkTimelineItem>>,
    own: Option<&UserId>,
    names: &Names,
) -> TimelineDiff {
    let timeline_item = |item: &Arc<SdkTimelineItem>| timeline_item(item, own, names);
    match diff {
        VectorDiff::Append { values } => TimelineDiff::Append {
            items: values.iter().map(&timeline_item).collect(),
        },
        VectorDiff::Clear => TimelineDiff::Clear,
        VectorDiff::PushFront { value } => TimelineDiff::PushFront {
            item: timeline_item(&value),
        },
        VectorDiff::PushBack { value } => TimelineDiff::PushBack {
            item: timeline_item(&value),
        },
        VectorDiff::PopFront => TimelineDiff::PopFront,
        VectorDiff::PopBack => TimelineDiff::PopBack,
        VectorDiff::Insert { index: i, value } => TimelineDiff::Insert {
            index: index(i),
            item: timeline_item(&value),
        },
        VectorDiff::Set { index: i, value } => TimelineDiff::Set {
            index: index(i),
            item: timeline_item(&value),
        },
        VectorDiff::Remove { index: i } => TimelineDiff::Remove { index: index(i) },
        VectorDiff::Truncate { length } => TimelineDiff::Truncate {
            length: index(length),
        },
        VectorDiff::Reset { values } => TimelineDiff::Reset {
            items: values.iter().map(&timeline_item).collect(),
        },
    }
}

pub(super) fn timeline_item(
    item: &Arc<SdkTimelineItem>,
    own: Option<&UserId>,
    names: &Names,
) -> TimelineItem {
    let content = match item.kind() {
        TimelineItemKind::Event(event) => TimelineItemContent::Event {
            event: timeline_event(event, own, names),
        },
        TimelineItemKind::Virtual(VirtualTimelineItem::DateDivider(ts)) => {
            TimelineItemContent::DateDivider {
                timestamp_ms: millis(*ts),
            }
        }
        TimelineItemKind::Virtual(VirtualTimelineItem::ReadMarker) => {
            TimelineItemContent::ReadMarker
        }
        TimelineItemKind::Virtual(VirtualTimelineItem::TimelineStart) => {
            TimelineItemContent::TimelineStart
        }
    };
    TimelineItem {
        id: item.unique_id().0.clone(),
        content,
    }
}

fn timeline_event(event: &EventTimelineItem, own: Option<&UserId>, names: &Names) -> TimelineEvent {
    let mut read_by: Vec<ReadReceipt> = event
        .read_receipts()
        .iter()
        .filter(|(user, _)| own != Some(user.as_ref()))
        .map(|(user, receipt)| ReadReceipt {
            user_id: user.to_string(),
            name: names.get(user).cloned(),
            timestamp_ms: receipt.ts.map(millis),
        })
        .collect();
    read_by.sort_by_key(|r| std::cmp::Reverse(r.timestamp_ms));
    let send_state = match event.send_state() {
        None | Some(EventSendState::Sent { .. }) => SendState::Sent,
        Some(EventSendState::NotSentYet { .. }) => SendState::Sending,
        Some(EventSendState::SendingFailed { error, .. }) => SendState::Failed {
            error: error.to_string(),
        },
    };
    TimelineEvent {
        event_id: event.event_id().map(ToString::to_string),
        sender_id: event.sender().to_string(),
        sender_name: display_name(event.sender_profile()),
        is_own: event.is_own(),
        timestamp_ms: millis(event.timestamp()),
        content: event_content(event.content()),
        is_edited: event.content().as_message().is_some_and(|m| m.is_edited()),
        send_state,
        in_reply_to: event
            .content()
            .in_reply_to()
            .map(|reply| reply_preview(&reply, own)),
        can_reply: event.can_be_replied_to(),
        read_by,
    }
}

fn reply_preview(reply: &InReplyToDetails, own: Option<&UserId>) -> ReplyPreview {
    match &reply.event {
        TimelineDetails::Ready(quoted) => ReplyPreview {
            event_id: reply.event_id.to_string(),
            sender_id: Some(quoted.sender.to_string()),
            sender_name: display_name(&quoted.sender_profile)
                .or_else(|| Some(quoted.sender.localpart().to_owned())),
            is_own: own == Some(&*quoted.sender),
            content: Some(event_content(&quoted.content)),
        },
        _ => ReplyPreview {
            event_id: reply.event_id.to_string(),
            sender_id: None,
            sender_name: None,
            is_own: false,
            content: None,
        },
    }
}

pub(super) fn event_content(content: &SdkContent) -> EventContent {
    let state = |change| EventContent::State { change };
    match content {
        SdkContent::MsgLike(msg_like) => EventContent::Message {
            body: message_body(&msg_like.kind),
        },
        SdkContent::MembershipChange(change) => state(membership(change)),
        SdkContent::ProfileChange(change) => state(profile(change)),
        SdkContent::OtherState(other) => state(other_state(other)),
        SdkContent::FailedToParseMessageLike { event_type, .. } => EventContent::Message {
            body: MessageBody::Unsupported {
                event_type: event_type.to_string(),
            },
        },
        SdkContent::FailedToParseState { event_type, .. } => state(StateChange::Other {
            event_type: event_type.to_string(),
        }),
        SdkContent::CallInvite | SdkContent::RtcNotification { .. } => state(StateChange::Call),
    }
}

fn media(kind: MediaKind, caption: &str) -> MessageBody {
    MessageBody::Media {
        kind,
        caption: caption.to_owned(),
    }
}

/// A message's unified body.
pub(super) fn msgtype_body(msgtype: &MessageType) -> MessageBody {
    match msgtype {
        MessageType::Text(c) => MessageBody::Text {
            text: c.body.clone(),
        },
        MessageType::Emote(c) => MessageBody::Emote {
            text: c.body.clone(),
        },
        MessageType::Notice(c) => MessageBody::Notice {
            text: c.body.clone(),
        },
        MessageType::ServerNotice(c) => MessageBody::Notice {
            text: c.body.clone(),
        },
        MessageType::Image(c) => media(MediaKind::Image, &c.body),
        MessageType::Video(c) => media(MediaKind::Video, &c.body),
        MessageType::Audio(c) => media(MediaKind::Audio, &c.body),
        MessageType::File(c) => media(MediaKind::File, &c.body),
        MessageType::Location(c) => media(MediaKind::Location, &c.body),
        // Verification requests and custom msgtypes all carry a fallback body.
        other => MessageBody::Text {
            text: other.body().to_owned(),
        },
    }
}

fn message_body(kind: &MsgLikeKind) -> MessageBody {
    match kind {
        MsgLikeKind::Message(message) => msgtype_body(message.msgtype()),
        MsgLikeKind::Sticker(sticker) => media(MediaKind::Sticker, &sticker.content().body),
        MsgLikeKind::Poll(poll) => MessageBody::Poll {
            question: poll.fallback_text().unwrap_or_default(),
        },
        MsgLikeKind::Redacted => MessageBody::Redacted,
        MsgLikeKind::UnableToDecrypt(_) => MessageBody::UnableToDecrypt,
        MsgLikeKind::Other(other) => MessageBody::Unsupported {
            event_type: other.event_type().to_string(),
        },
        MsgLikeKind::LiveLocation(_) => media(MediaKind::Location, ""),
    }
}

fn membership(change: &RoomMembershipChange) -> StateChange {
    let user = change
        .display_name()
        .unwrap_or_else(|| change.user_id().to_string());
    let change = match change.change() {
        Some(SdkMembershipChange::Joined | SdkMembershipChange::KnockAccepted) => {
            MembershipChange::Joined
        }
        Some(SdkMembershipChange::Left) => MembershipChange::Left,
        Some(SdkMembershipChange::Invited) => MembershipChange::Invited,
        Some(SdkMembershipChange::InvitationAccepted) => MembershipChange::InvitationAccepted,
        Some(SdkMembershipChange::InvitationRejected) => MembershipChange::InvitationRejected,
        Some(SdkMembershipChange::InvitationRevoked) => MembershipChange::InvitationRevoked,
        Some(SdkMembershipChange::Kicked) => MembershipChange::Kicked,
        Some(SdkMembershipChange::Banned | SdkMembershipChange::KickedAndBanned) => {
            MembershipChange::Banned
        }
        Some(SdkMembershipChange::Unbanned) => MembershipChange::Unbanned,
        Some(SdkMembershipChange::Knocked) => MembershipChange::Knocked,
        _ => MembershipChange::Other,
    };
    StateChange::Membership { user, change }
}

fn profile(change: &MemberProfileChange) -> StateChange {
    match change.displayname_change() {
        Some(name) => StateChange::DisplayNameChanged {
            user: name
                .old
                .clone()
                .unwrap_or_else(|| change.user_id().to_string()),
            new_name: name.new.clone(),
        },
        None => StateChange::AvatarChanged {
            user: change.user_id().to_string(),
        },
    }
}

fn other_state(state: &OtherState) -> StateChange {
    match state.content() {
        AnyOtherStateEventContentChange::RoomCreate(_) => StateChange::RoomCreated,
        AnyOtherStateEventContentChange::RoomName(change) => StateChange::RoomNameChanged {
            name: match change {
                StateEventContentChange::Original { content, .. } => Some(content.name.clone()),
                StateEventContentChange::Redacted(_) => None,
            },
        },
        AnyOtherStateEventContentChange::RoomTopic(change) => StateChange::RoomTopicChanged {
            topic: match change {
                StateEventContentChange::Original { content, .. } => Some(content.topic.clone()),
                StateEventContentChange::Redacted(_) => None,
            },
        },
        AnyOtherStateEventContentChange::RoomAvatar(_) => StateChange::RoomAvatarChanged,
        AnyOtherStateEventContentChange::RoomEncryption(_) => StateChange::EncryptionEnabled,
        other => StateChange::Other {
            event_type: other.event_type().to_string(),
        },
    }
}
