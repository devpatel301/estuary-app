//! Details of single messages: Estuary's "forwarded" mark (Matrix has no standard one, so it is a
//! custom content key only Estuary shows) and "Message info" (who read a message, from the read
//! receipts on it and on later messages).

use std::collections::HashSet;

use matrix_sdk::ruma::{
    EventId, MilliSecondsSinceUnixEpoch, OwnedUserId, UserId,
    events::{Mentions, room::message::RoomMessageEventContent},
};
use matrix_sdk_ui::timeline::{EventTimelineItem, Timeline};

use super::convert;
use crate::{
    api::{chat_info::MessageInfo, types::ReadReceipt},
    error::CoreError,
};

/// The content key of forwarded messages (`true`).
const FORWARDED_KEY: &str = "chat.estuary.forwarded";

/// Extra content that marks a message as forwarded.
pub(super) fn forwarded_marker() -> serde_json::Map<String, serde_json::Value> {
    let mut extra = serde_json::Map::new();
    extra.insert(FORWARDED_KEY.to_owned(), serde_json::Value::Bool(true));
    extra
}

/// Whether `event` was marked as forwarded (by Estuary). A local echo isn't, until it is sent.
pub(super) fn is_forwarded(event: &EventTimelineItem) -> bool {
    #[derive(serde::Deserialize)]
    struct Event {
        #[serde(default)]
        content: Content,
    }
    #[derive(Default, serde::Deserialize)]
    struct Content {
        #[serde(rename = "chat.estuary.forwarded", default)]
        forwarded: bool,
    }
    let Some(raw) = event.original_json() else {
        return false;
    };
    let json = raw.json().get();
    // Most events don't have it: skip parsing them.
    json.contains(FORWARDED_KEY)
        && serde_json::from_str::<Event>(json).is_ok_and(|event| event.content.forwarded)
}

/// Sends `text` (with `html` formatting, if any) copied from another chat, marked as forwarded
/// if `forwarded`. It mentions nobody, so nobody named in it is notified.
pub(super) async fn send_forwarded_text(
    timeline: &Timeline,
    text: String,
    html: Option<String>,
    forwarded: bool,
) -> Result<(), CoreError> {
    let mut content = match html {
        Some(html) => RoomMessageEventContent::text_html(text, html),
        None => RoomMessageEventContent::text_plain(text),
    };
    content.mentions = Some(Mentions::new());
    timeline
        .send_with_extra_content(content.into(), forwarded.then(forwarded_marker))
        .await
        .map(drop)
        .map_err(|e| CoreError::network(format!("cannot send message: {e}")))
}

/// When message `event_id` was sent and edited, and who read it: everyone whose read receipt is
/// on it or on a later message, other than the user (`own`) and the sender. Matrix doesn't say
/// who received a message.
pub(super) async fn message_info(
    timeline: &Timeline,
    own: Option<&UserId>,
    event_id: &str,
) -> Result<MessageInfo, CoreError> {
    let id = EventId::parse(event_id)
        .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
    let items = timeline.items().await;
    let start = items
        .iter()
        .position(|item| item.as_event().and_then(|e| e.event_id()) == Some(&*id))
        .ok_or_else(|| CoreError::not_found("that message"))?;
    let Some(event) = items[start].as_event() else {
        return Err(CoreError::not_found("that message"));
    };
    let sender = event.sender().to_owned();
    // Each person's receipt is on the latest message they read; it covers everything before.
    let mut seen = HashSet::new();
    let mut readers: Vec<(OwnedUserId, Option<MilliSecondsSinceUnixEpoch>)> = Vec::new();
    for item in items.iter().skip(start) {
        let Some(later) = item.as_event() else {
            continue;
        };
        for (user, receipt) in later.read_receipts() {
            if *user == sender || Some(user.as_ref()) == own || !seen.insert(user.clone()) {
                continue;
            }
            readers.push((user.clone(), receipt.ts));
        }
    }
    let room = timeline.room();
    let mut read_by = Vec::with_capacity(readers.len());
    for (user, ts) in readers {
        let member = room.get_member_no_sync(&user).await.ok().flatten();
        read_by.push(ReadReceipt {
            user_id: user.to_string(),
            name: Some(
                member
                    .as_ref()
                    .and_then(|m| m.display_name().map(ToOwned::to_owned))
                    .unwrap_or_else(|| user.localpart().to_owned()),
            ),
            avatar_url: member
                .as_ref()
                .and_then(|m| m.avatar_url().map(ToString::to_string)),
            timestamp_ms: ts.map(convert::millis),
        });
    }
    read_by.sort_by_key(|r| std::cmp::Reverse(r.timestamp_ms));
    let edited_ms = event
        .latest_edit_json()
        .and_then(|raw| {
            raw.get_field::<MilliSecondsSinceUnixEpoch>("origin_server_ts")
                .ok()
                .flatten()
        })
        .map(convert::millis);
    Ok(MessageInfo {
        sent_ms: convert::millis(event.timestamp()),
        edited_ms,
        read_by,
        delivered_to: Vec::new(),
        tracks_delivery: false,
    })
}
