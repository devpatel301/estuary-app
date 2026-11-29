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
    EventContent, MediaInfo, MediaKind, MembershipChange, MessageBody, PollAnswer, PollInfo,
    ReactionGroup, Reactor, ReadReceipt, ReplyPreview, SendState, StateChange, TimelineDiff,
    TimelineEvent, TimelineItem, TimelineItemContent,
};

/// The plain text of a text message (for thread summaries and previews).
pub(super) fn plain_text(body: &MessageBody) -> Option<String> {
    match body {
        MessageBody::Text { text, .. }
        | MessageBody::Emote { text, .. }
        | MessageBody::Notice { text, .. } => Some(text.clone()),
        MessageBody::Media { caption, .. } if !caption.is_empty() => Some(caption.clone()),
        MessageBody::Poll { question, .. } => Some(question.clone()),
        MessageBody::Location { description, .. } => description.clone(),
        MessageBody::Contact { contacts } => contacts.first().map(|c| c.name.clone()),
        _ => None,
    }
}

/// A message's formatted body as sanitized HTML: only the tags and attributes the Matrix spec
/// suggests (no scripts, styles, event handlers or unknown tags; links limited to safe schemes,
/// plus `matrix:` links to people, rooms and messages), without the reply fallback.
pub(super) fn sanitized_html(
    formatted: Option<&matrix_sdk::ruma::events::room::message::FormattedBody>,
) -> Option<String> {
    use matrix_sdk::ruma::{
        events::room::message::MessageFormat,
        html::{Html, SanitizerConfig},
    };
    let formatted = formatted.filter(|f| f.format == MessageFormat::Html)?;
    let html = Html::parse(&formatted.body);
    // Compat: the spec's list plus `matrix:` hrefs (matrix-org/matrix-spec#1108).
    html.sanitize_with(&SanitizerConfig::compat().remove_reply_fallback());
    Some(html.to_string()).filter(|h| !h.trim().is_empty())
}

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

/// People with read receipts or reactions: display name and avatar.
pub(super) type Names = HashMap<OwnedUserId, Known>;

/// A person's display name (or user ID localpart) and avatar.
#[derive(Debug, Clone)]
pub(super) struct Known {
    pub(super) name: String,
    pub(super) avatar: Option<String>,
}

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
            name: names.get(user).map(|known| known.name.clone()),
            avatar_url: names.get(user).and_then(|known| known.avatar.clone()),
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
    let reactions = event
        .reactions()
        .iter()
        .map(|(key, senders)| {
            let reactors: Vec<Reactor> = senders
                .keys()
                .map(|user| Reactor {
                    user_id: user.to_string(),
                    name: names
                        .get(user)
                        .map_or_else(|| user.localpart().to_owned(), |known| known.name.clone()),
                    avatar_url: names.get(user).and_then(|known| known.avatar.clone()),
                })
                .collect();
            ReactionGroup {
                key: key.clone(),
                count: u32::try_from(senders.len()).unwrap_or(u32::MAX),
                senders: reactors.iter().map(|r| r.name.clone()).collect(),
                reactors,
                is_own: own.is_some_and(|own| senders.contains_key(own)),
            }
        })
        .collect();
    let redacted = matches!(
        event.content(),
        SdkContent::MsgLike(m) if matches!(m.kind, MsgLikeKind::Redacted)
    );
    let thread = match event.content() {
        SdkContent::MsgLike(m) => m.thread_summary.as_ref().map(|summary| {
            let latest = match &summary.latest_event {
                TimelineDetails::Ready(latest) => Some(latest),
                _ => None,
            };
            crate::api::types::ThreadInfo {
                replies: summary.num_replies,
                latest_sender: latest.map(|e| {
                    display_name(&e.sender_profile)
                        .unwrap_or_else(|| e.sender.localpart().to_owned())
                }),
                latest_text: latest.and_then(|e| match event_content(&e.content) {
                    EventContent::Message { body } => plain_text(&body),
                    EventContent::State { .. } => None,
                }),
            }
        }),
        _ => None,
    };
    let thread_root = match event.content() {
        SdkContent::MsgLike(m) => m.thread_root.as_ref().map(ToString::to_string),
        _ => None,
    };
    TimelineEvent {
        thread,
        thread_root,
        local_id: event.transaction_id().map(ToString::to_string),
        link_preview: None,
        is_forwarded: super::message_info::is_forwarded(event),
        reactions,
        can_edit: event.is_editable(),
        can_delete: event.is_own() && !redacted,
        sender_avatar: match event.sender_profile() {
            TimelineDetails::Ready(profile) => profile.avatar_url.as_ref().map(ToString::to_string),
            _ => None,
        },
        event_id: event.event_id().map(ToString::to_string),
        sender_id: event.sender().to_string(),
        sender_name: display_name(event.sender_profile()),
        is_own: event.is_own(),
        timestamp_ms: millis(event.timestamp()),
        content: match event.content() {
            SdkContent::MsgLike(m) => match &m.kind {
                MsgLikeKind::Poll(poll) => EventContent::Message {
                    body: poll_body(poll, own, event.is_own()),
                },
                _ => event_content(event.content()),
            },
            other => event_content(other),
        },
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

/// A poll with its answers and votes; `own` marks the user's votes.
pub(super) fn poll_body(
    poll: &matrix_sdk_ui::timeline::PollState,
    own: Option<&UserId>,
    own_poll: bool,
) -> MessageBody {
    let results = poll.results();
    let ended = results.end_time.is_some();
    let mut voters = std::collections::HashSet::new();
    let answers = results
        .answers
        .iter()
        .map(|answer| {
            let votes = results.votes.get(&answer.id);
            if let Some(votes) = votes {
                voters.extend(votes.iter().cloned());
            }
            PollAnswer {
                id: answer.id.clone(),
                text: answer.text.clone(),
                votes: votes.map_or(0, |v| u32::try_from(v.len()).unwrap_or(u32::MAX)),
                is_own_vote: own
                    .is_some_and(|own| votes.is_some_and(|v| v.iter().any(|u| u == own))),
            }
        })
        .collect();
    MessageBody::Poll {
        question: results.question,
        poll: Some(PollInfo {
            answers,
            max_selections: u32::try_from(results.max_selections).unwrap_or(1).max(1),
            disclosed: matches!(
                results.kind,
                matrix_sdk::ruma::events::poll::start::PollKind::Disclosed
            ),
            voters: u32::try_from(voters.len()).unwrap_or(u32::MAX),
            ended,
            can_end: own_poll && !ended,
        }),
    }
}

/// A place from its `geo:` URI (`geo:lat,lon[,alt][;u=…]`); the body describes it unless it is
/// the usual "Location was shared at geo:…" fallback.
fn location_body(geo_uri: &str, body: &str) -> MessageBody {
    let coordinates = geo_uri.strip_prefix("geo:").and_then(|rest| {
        let mut parts = rest.split(';').next()?.split(',');
        let latitude = parts.next()?.trim().parse::<f64>().ok()?;
        let longitude = parts.next()?.trim().parse::<f64>().ok()?;
        Some((latitude, longitude))
    });
    match coordinates {
        Some((latitude, longitude)) => MessageBody::Location {
            latitude,
            longitude,
            description: Some(body.trim())
                .filter(|b| !b.is_empty() && !b.contains("geo:"))
                .map(str::to_owned),
            live_until_ms: None,
        },
        None => media(MediaKind::Location, body),
    }
}

fn media(kind: MediaKind, caption: &str) -> MessageBody {
    MessageBody::Media {
        kind,
        caption: caption.to_owned(),
        media: None,
    }
}

/// Marks a source whose server-made thumbnail is wanted.
pub(super) const THUMBNAIL: &str = "t:";

fn source_json(source: &matrix_sdk::ruma::events::room::MediaSource) -> String {
    serde_json::to_string(source).unwrap_or_default()
}

fn uint(n: Option<matrix_sdk::ruma::UInt>) -> Option<u32> {
    n.and_then(|n| u32::try_from(u64::from(n)).ok())
}

fn file_info(
    source: &matrix_sdk::ruma::events::room::MediaSource,
    thumbnail: Option<&matrix_sdk::ruma::events::room::MediaSource>,
    mimetype: Option<&String>,
    filename: &str,
) -> MediaInfo {
    MediaInfo {
        source: source_json(source),
        thumbnail: thumbnail.map(source_json),
        mimetype: mimetype.cloned(),
        filename: Some(filename.to_owned()).filter(|f| !f.is_empty()),
        size: None,
        width: None,
        height: None,
        duration_ms: None,
        is_voice: false,
        waveform: Vec::new(),
        is_round: false,
        is_gif: false,
        view_once: false,
    }
}

fn media_body(kind: MediaKind, caption: Option<&str>, info: MediaInfo) -> MessageBody {
    MessageBody::Media {
        kind,
        caption: caption.unwrap_or_default().to_owned(),
        media: Some(info),
    }
}

/// A message's unified body.
pub(super) fn msgtype_body(msgtype: &MessageType) -> MessageBody {
    match msgtype {
        MessageType::Text(c) => MessageBody::Text {
            text: c.body.clone(),
            html: sanitized_html(c.formatted.as_ref()),
        },
        MessageType::Emote(c) => MessageBody::Emote {
            text: c.body.clone(),
            html: sanitized_html(c.formatted.as_ref()),
        },
        MessageType::Notice(c) => MessageBody::Notice {
            text: c.body.clone(),
            html: sanitized_html(c.formatted.as_ref()),
        },
        MessageType::ServerNotice(c) => MessageBody::Notice {
            text: c.body.clone(),
            html: None,
        },
        MessageType::Image(c) => {
            let info = c.info.as_deref();
            let mut media = file_info(
                &c.source,
                info.and_then(|i| i.thumbnail_source.as_ref()),
                info.and_then(|i| i.mimetype.as_ref()),
                c.filename(),
            );
            // No thumbnail sent along: ask the server for one (unencrypted files only).
            if media.thumbnail.is_none()
                && matches!(
                    c.source,
                    matrix_sdk::ruma::events::room::MediaSource::Plain(_)
                )
            {
                media.thumbnail = Some(format!("{THUMBNAIL}{}", media.source));
            }
            media.size = info.and_then(|i| i.size).map(u64::from);
            media.width = uint(info.and_then(|i| i.width));
            media.height = uint(info.and_then(|i| i.height));
            media_body(MediaKind::Image, c.caption(), media)
        }
        MessageType::Video(c) => {
            let info = c.info.as_deref();
            let mut media = file_info(
                &c.source,
                info.and_then(|i| i.thumbnail_source.as_ref()),
                info.and_then(|i| i.mimetype.as_ref()),
                c.filename(),
            );
            media.size = info.and_then(|i| i.size).map(u64::from);
            media.width = uint(info.and_then(|i| i.width));
            media.height = uint(info.and_then(|i| i.height));
            media.duration_ms = info
                .and_then(|i| i.duration)
                .and_then(|d| u64::try_from(d.as_millis()).ok());
            media_body(MediaKind::Video, c.caption(), media)
        }
        MessageType::Audio(c) => {
            let info = c.info.as_deref();
            let mut media = file_info(
                &c.source,
                None,
                info.and_then(|i| i.mimetype.as_ref()),
                c.filename(),
            );
            media.size = info.and_then(|i| i.size).map(u64::from);
            media.duration_ms = info
                .and_then(|i| i.duration)
                .or_else(|| c.audio.as_ref().map(|a| a.duration))
                .and_then(|d| u64::try_from(d.as_millis()).ok());
            media.is_voice = c.voice.is_some();
            media.waveform = c
                .audio
                .as_ref()
                .map(|a| {
                    a.waveform
                        .iter()
                        .map(|v| {
                            u16::try_from(u64::from(v.get())).map_or(0.0, |v| f32::from(v) / 1024.0)
                        })
                        .collect()
                })
                .unwrap_or_default();
            media_body(MediaKind::Audio, c.caption(), media)
        }
        MessageType::File(c) => {
            let info = c.info.as_deref();
            let mut media = file_info(
                &c.source,
                info.and_then(|i| i.thumbnail_source.as_ref()),
                info.and_then(|i| i.mimetype.as_ref()),
                c.filename(),
            );
            media.size = info.and_then(|i| i.size).map(u64::from);
            media_body(MediaKind::File, c.caption(), media)
        }
        MessageType::Location(c) => location_body(&c.geo_uri, &c.body),
        // Verification requests and custom msgtypes all carry a fallback body.
        other => MessageBody::Text {
            text: other.body().to_owned(),
            html: None,
        },
    }
}

fn message_body(kind: &MsgLikeKind) -> MessageBody {
    match kind {
        MsgLikeKind::Message(message) => msgtype_body(message.msgtype()),
        MsgLikeKind::Sticker(sticker) => {
            let content = sticker.content();
            let source: matrix_sdk::ruma::events::room::MediaSource = content.source.clone().into();
            let mut media = file_info(&source, None, content.info.mimetype.as_ref(), "");
            media.width = uint(content.info.width);
            media.height = uint(content.info.height);
            media_body(MediaKind::Sticker, None, media)
        }
        MsgLikeKind::Poll(poll) => poll_body(poll, None, false),
        MsgLikeKind::Redacted => MessageBody::Redacted,
        MsgLikeKind::UnableToDecrypt(_) => MessageBody::UnableToDecrypt,
        MsgLikeKind::Other(other) => MessageBody::Unsupported {
            event_type: other.event_type().to_string(),
        },
        MsgLikeKind::LiveLocation(state) => {
            let until = millis(state.ts())
                .saturating_add(u64::try_from(state.timeout().as_millis()).unwrap_or(u64::MAX));
            let description = state.description().unwrap_or_default();
            match state.latest_location() {
                Some(latest) => match location_body(latest.geo_uri(), description) {
                    MessageBody::Location {
                        latitude,
                        longitude,
                        description,
                        ..
                    } => MessageBody::Location {
                        latitude,
                        longitude,
                        description,
                        live_until_ms: Some(if state.is_live() { until } else { 1 }),
                    },
                    other => other,
                },
                None => media(MediaKind::Location, description),
            }
        }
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
