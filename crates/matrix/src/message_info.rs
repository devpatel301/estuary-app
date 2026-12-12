//! Details of single messages: sending forwards (MSC4553, see `forward`) and "Message info"
//! (who read a message, from the read receipts on it and on later messages).

use std::collections::HashSet;

use matrix_sdk::ruma::{
    EventId, MilliSecondsSinceUnixEpoch, OwnedUserId, UserId,
    events::{Mentions, room::message::RoomMessageEventContent},
};
use matrix_sdk_ui::timeline::{Timeline, TimelineDetails};
use serde_json::{Map, Value};

use super::{convert, forward};
use estuary_base::{
    api::{chat_info::MessageInfo, types::ReadReceipt},
    error::CoreError,
};

/// Extra content with Estuary's mark from before MSC4553, for a file forwarded from another
/// network (there is no Matrix original to embed).
pub(super) fn forwarded_marker() -> Map<String, Value> {
    let mut extra = Map::new();
    extra.insert(forward::ESTUARY_KEY.to_owned(), Value::Bool(true));
    extra
}

/// Sends `text` (with `html` formatting, if any) copied from another chat. With `forwarded`
/// (an MSC4553 object, see `forward::object`), it is sent as a forward: the original's content
/// with Extera's fallback for other clients (`actor`: the original sender's name, for an emote;
/// `via`: servers for the link to the original). It mentions nobody, so nobody named in it is
/// notified.
pub(super) async fn send_forwarded_text(
    timeline: &Timeline,
    text: String,
    html: Option<String>,
    forwarded: Option<(Map<String, Value>, Option<String>)>,
    via: &[&str],
) -> Result<(), CoreError> {
    let sent = |e| CoreError::network(format!("cannot send message: {e}"));
    if let Some((object, actor)) = forwarded {
        // A text original, or the text itself as the original (e.g. not a text message).
        let (object, top) = match forward::text_content(&object, actor.as_deref(), via) {
            Some(top) => (object, top),
            None => {
                let object = forward::object_without_origin(&text, html.as_deref());
                let top = forward::text_content(&object, None, via)
                    .ok_or_else(|| CoreError::invalid_argument("message is empty"))?;
                (object, top)
            }
        };
        let content: RoomMessageEventContent = serde_json::from_value(Value::Object(top))
            .map_err(|e| CoreError::invalid_argument(format!("cannot forward it: {e}")))?;
        let mut extra = Map::new();
        extra.insert(forward::KEY.to_owned(), Value::Object(object));
        return timeline
            .send_with_extra_content(content.into(), Some(extra))
            .await
            .map(drop)
            .map_err(sent);
    }
    let mut content = match html {
        Some(html) => RoomMessageEventContent::text_html(text, html),
        None => RoomMessageEventContent::text_plain(text),
    };
    content.mentions = Some(Mentions::new());
    timeline.send(content.into()).await.map(drop).map_err(sent)
}

/// When message `event_id` was sent and edited, and who read it: everyone whose read receipt is
/// on it or on a later message, other than the user (`own`) and the sender. Matrix doesn't say
/// who received a message.
pub(super) async fn message_info(
    timeline: &Timeline,
    own: Option<&UserId>,
    people: &super::people::People,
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
        let mut name = member
            .as_ref()
            .and_then(|m| m.display_name().map(ToOwned::to_owned));
        let mut avatar_url = member
            .as_ref()
            .and_then(|m| m.avatar_url().map(ToString::to_string));
        // Someone the store doesn't know: what the timeline looked up (makes no request).
        if name.is_none()
            && let Some(person) = people.cached(room.room_id(), &user)
        {
            name = person.name;
            avatar_url = avatar_url.or(person.avatar);
        }
        read_by.push(ReadReceipt {
            user_id: user.to_string(),
            name: Some(name.unwrap_or_else(|| user.localpart().to_owned())),
            avatar_url,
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
    // Readable thanks to keys someone shared on inviting the user (MSC4268).
    let history_shared_by = event.forwarder().map(|user| {
        let name = match event.forwarder_profile() {
            Some(TimelineDetails::Ready(profile)) => profile.display_name.clone(),
            _ => None,
        };
        name.unwrap_or_else(|| user.to_string())
    });
    Ok(MessageInfo {
        sent_ms: convert::millis(event.timestamp()),
        edited_ms,
        read_by,
        delivered_to: Vec::new(),
        tracks_delivery: false,
        history_shared_by,
    })
}
