//! New messages to notify, read from the event cache: what sync brings in, and messages that
//! become readable once their keys arrive.
//!
//! A message is notified once, if it is from someone else, newer than what the user has read,
//! and the account's push rules say so (which covers muted rooms and "mentions only"). Messages
//! that arrived while the app wasn't running are notified on the next start, back to the latest
//! one notified before (at most a day). Message text is never logged.

use std::{
    collections::{HashSet, VecDeque},
    sync::Arc,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use matrix_sdk::{
    Client, Room, RoomState,
    deserialized_responses::TimelineEvent,
    notification_settings::RoomNotificationMode,
    ruma::{
        OwnedEventId, OwnedUserId, UserId,
        events::{
            AnySyncMessageLikeEvent, AnySyncTimelineEvent, SyncMessageLikeEvent,
            receipt::{ReceiptThread, ReceiptType},
            room::message::{MessageType, Relation, sanitize::remove_plain_reply_fallback},
        },
    },
};
use tokio::sync::broadcast::{
    self,
    error::{RecvError, TryRecvError},
};
use tracing::warn;

use super::{convert, index::MessageIndex};
use crate::api::types::{ChatRef, IncomingMessage, MediaKind, MessageBody, NetworkKind};

/// Collects updates briefly, so a burst in one room is looked at once.
const BATCH_DELAY: Duration = Duration::from_millis(300);
/// Older messages are never notified (e.g. after days offline).
const MAX_AGE_MS: u64 = 24 * 60 * 60 * 1000;
/// Notified (or deliberately skipped) events remembered, so none is notified twice.
const REMEMBERED: usize = 1024;

pub(super) async fn run(
    client: Client,
    account_id: Arc<str>,
    index: MessageIndex,
    tx: broadcast::Sender<IncomingMessage>,
) {
    let Some(event_cache) = client.event_cache() else {
        return;
    };
    let mut updates = event_cache.subscribe_to_room_generic_updates();
    let now = now_ms();
    let since = match index.notified_until().await {
        Ok(Some(ms)) => ms.max(now.saturating_sub(MAX_AGE_MS)),
        Ok(None) => now,
        Err(e) => {
            warn!("cannot read the notification watermark: {e}");
            now
        }
    };
    let mut notifier = Notifier {
        account_id,
        since,
        newest: since,
        seen: VecDeque::new(),
        seen_set: HashSet::new(),
    };
    let mut dirty = HashSet::new();
    loop {
        match updates.recv().await {
            Ok(update) => {
                dirty.insert(update.room_id);
            }
            Err(RecvError::Lagged(_)) => {}
            Err(RecvError::Closed) => return,
        }
        tokio::time::sleep(BATCH_DELAY).await;
        loop {
            match updates.try_recv() {
                Ok(update) => {
                    dirty.insert(update.room_id);
                }
                Err(TryRecvError::Lagged(_)) => {}
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Closed) => return,
            }
        }
        let before = notifier.newest;
        for room_id in dirty.drain() {
            let Some(room) = client.get_room(&room_id) else {
                continue;
            };
            for message in notifier.room(&client, &room).await {
                let _ = tx.send(message);
            }
        }
        if notifier.newest > before
            && let Err(e) = index.set_notified_until(notifier.newest).await
        {
            warn!("cannot store the notification watermark: {e}");
        }
    }
}

struct Notifier {
    account_id: Arc<str>,
    /// Messages up to here were there before this run.
    since: u64,
    /// The newest message looked at.
    newest: u64,
    seen: VecDeque<OwnedEventId>,
    seen_set: HashSet<OwnedEventId>,
}

impl Notifier {
    /// The room's new messages to notify.
    async fn room(&mut self, client: &Client, room: &Room) -> Vec<IncomingMessage> {
        if room.state() != RoomState::Joined {
            return Vec::new();
        }
        let Some(own) = client.user_id() else {
            return Vec::new();
        };
        let Some(event_cache) = client.event_cache() else {
            return Vec::new();
        };
        let Ok((cache, _drop_handles)) = event_cache.room(room.room_id()).await else {
            return Vec::new();
        };
        let Ok(events) = cache.events().await else {
            return Vec::new();
        };

        // Newest first, down to what was there before this run.
        let mut candidates = Vec::new();
        for event in events.iter().rev() {
            let Some(message) = message(event) else {
                continue;
            };
            if message.timestamp_ms <= self.since {
                break;
            }
            if message.sender != own && !self.seen_set.contains(&message.event_id) {
                candidates.push((message, event.push_actions().map(<[_]>::to_vec)));
            }
        }
        if candidates.is_empty() {
            return Vec::new();
        }

        let read_until = read_until(room, own).await;
        let mut mode = None;
        let mut notified = Vec::new();
        for (message, actions) in candidates.into_iter().rev() {
            self.remember(message.event_id.clone());
            self.newest = self.newest.max(message.timestamp_ms);
            if message.timestamp_ms <= read_until {
                continue;
            }
            let notify = match &actions {
                Some(actions) => actions.iter().any(|a| a.should_notify()),
                // Decrypted after sync, without push actions: follow the room's setting.
                None => {
                    if mode.is_none() {
                        mode = Some(room.notification_mode().await);
                    }
                    matches!(mode, Some(None | Some(RoomNotificationMode::AllMessages)))
                }
            };
            if !notify {
                continue;
            }
            let member = room
                .get_member_no_sync(&message.sender)
                .await
                .ok()
                .flatten();
            let sender_name = member
                .as_ref()
                .and_then(|m| m.display_name().map(ToOwned::to_owned));
            let sender_avatar = member
                .as_ref()
                .and_then(|m| m.avatar_url().map(ToString::to_string));
            let is_direct = room.is_direct().await.unwrap_or(false);
            // A direct chat without its own picture shows the other person's.
            let chat_avatar = room
                .avatar_url()
                .map(|url| url.to_string())
                .or_else(|| is_direct.then(|| sender_avatar.clone()).flatten());
            notified.push(IncomingMessage {
                chat: ChatRef {
                    account_id: self.account_id.to_string(),
                    network: NetworkKind::Matrix,
                    id: room.room_id().to_string(),
                },
                chat_name: room
                    .cached_display_name()
                    .map(|name| name.to_string())
                    .unwrap_or_else(|| room.room_id().to_string()),
                chat_avatar,
                is_direct,
                event_id: message.event_id.to_string(),
                sender_id: message.sender.to_string(),
                sender_name,
                sender_avatar,
                body: message.body,
                timestamp_ms: message.timestamp_ms,
                is_mention: actions.is_some_and(|a| a.iter().any(|a| a.is_highlight())),
            });
        }
        notified
    }

    fn remember(&mut self, event_id: OwnedEventId) {
        if self.seen_set.insert(event_id.clone()) {
            self.seen.push_back(event_id);
            if self.seen.len() > REMEMBERED
                && let Some(old) = self.seen.pop_front()
            {
                self.seen_set.remove(&old);
            }
        }
    }
}

pub(super) struct Message {
    pub(super) event_id: OwnedEventId,
    pub(super) sender: OwnedUserId,
    pub(super) timestamp_ms: u64,
    pub(super) body: MessageBody,
}

/// `event` as a message (text, media, sticker), for pinned message previews.
pub(super) fn message_of(event: &TimelineEvent) -> Option<Message> {
    message(event)
}

/// `event` as a notifiable message: a new message or sticker (not an edit).
fn message(event: &TimelineEvent) -> Option<Message> {
    let raw = event.raw();
    let kind: String = raw.get_field("type").ok()??;
    if kind != "m.room.message" && kind != "m.sticker" {
        return None;
    }
    match raw.deserialize().ok()? {
        AnySyncTimelineEvent::MessageLike(AnySyncMessageLikeEvent::RoomMessage(
            SyncMessageLikeEvent::Original(message),
        )) => {
            if matches!(message.content.relates_to, Some(Relation::Replacement(_))) {
                return None;
            }
            let body = match &message.content.msgtype {
                MessageType::Text(text) => MessageBody::Text {
                    text: remove_plain_reply_fallback(&text.body).to_owned(),
                    // Formatting for the notification (reply fallback removed).
                    html: convert::sanitized_html(text.formatted.as_ref()),
                },
                other => convert::msgtype_body(other),
            };
            Some(Message {
                event_id: message.event_id,
                sender: message.sender,
                timestamp_ms: convert::millis(message.origin_server_ts),
                body,
            })
        }
        AnySyncTimelineEvent::MessageLike(AnySyncMessageLikeEvent::Sticker(
            SyncMessageLikeEvent::Original(sticker),
        )) => Some(Message {
            event_id: sticker.event_id,
            sender: sticker.sender,
            timestamp_ms: convert::millis(sticker.origin_server_ts),
            body: MessageBody::Media {
                kind: MediaKind::Sticker,
                caption: String::new(),
                media: None,
            },
        }),
        _ => None,
    }
}

/// When the user last read the room (on any device), from their read receipts.
async fn read_until(room: &Room, own: &UserId) -> u64 {
    let mut until = 0;
    for kind in [ReceiptType::Read, ReceiptType::ReadPrivate] {
        if let Ok(Some((_, receipt))) = room
            .load_user_receipt(kind, &ReceiptThread::Unthreaded, own)
            .await
            && let Some(ts) = receipt.ts
        {
            until = until.max(convert::millis(ts));
        }
    }
    until
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX))
}
