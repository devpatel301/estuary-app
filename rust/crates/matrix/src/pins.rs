//! Pinned messages of a Matrix room (the `m.room.pinned_events` state event).
//!
//! The list of pins is room state, which sliding sync only sends for subscribed rooms: open chats
//! are subscribed (see [`super::subscriptions`]), and until the list has been synced it is read
//! from the server. The messages themselves come from matrix-sdk-ui's pinned-events timeline,
//! which loads them wherever they are in the room and keeps them decrypted, edited and redacted;
//! else from the open timeline; else from the server.

use std::{
    collections::HashMap,
    sync::{Arc, Weak},
};

use futures_util::{Stream, StreamExt, future, stream::BoxStream};
use matrix_sdk::{
    Room,
    ruma::{EventId, OwnedEventId, events::room::pinned_events::RoomPinnedEventsEventContent},
};
use matrix_sdk_ui::{
    eyeball_im::Vector,
    timeline::{
        EventTimelineItem, RoomExt as _, Timeline, TimelineFocus, TimelineItem,
        TimelineReadReceiptTracking,
    },
};
use tokio::sync::{mpsc, watch};

use super::convert;
use estuary_base::{
    api::types::{EventContent, PinnedMessage},
    error::CoreError,
    runtime,
};

/// The pins as the user just set them here, until the synced room state catches up.
#[derive(Clone)]
pub(super) struct LocalPins {
    ids: Vec<OwnedEventId>,
    /// The synced list when they were set.
    synced: Option<Vec<OwnedEventId>>,
}

/// The user's latest pin change in a timeline (see [`LocalPins`]).
pub(super) type Local = Arc<watch::Sender<Option<LocalPins>>>;

/// No pin change yet.
pub(super) fn local() -> Local {
    Arc::new(watch::channel(None).0)
}

/// The room's pinned event ids, oldest pin first: the user's own change if no newer list has
/// been synced since, else the synced list (`None`: not synced yet).
fn known(room: &Room, local: Option<&LocalPins>) -> Option<Vec<OwnedEventId>> {
    pick(room.pinned_event_ids(), local)
}

fn pick(synced: Option<Vec<OwnedEventId>>, local: Option<&LocalPins>) -> Option<Vec<OwnedEventId>> {
    match local {
        Some(local) if local.synced == synced => Some(local.ids.clone()),
        _ => synced,
    }
}

/// The server's list of pinned event ids.
async fn from_server(room: &Room) -> Result<Vec<OwnedEventId>, matrix_sdk::Error> {
    room.load_pinned_events()
        .await
        .map(Option::unwrap_or_default)
}

/// Pins or unpins `id` for everyone.
pub(super) async fn set(
    room: &Room,
    local: &Local,
    id: OwnedEventId,
    pinned: bool,
) -> Result<(), CoreError> {
    let failed = |e: matrix_sdk::Error| CoreError::network(format!("cannot change the pins: {e}"));
    // Start from the server's list: the synced one may be behind, and sending it would undo pins
    // made elsewhere meanwhile.
    let mut ids = from_server(room).await.map_err(failed)?;
    let changed = if pinned {
        let new = !ids.contains(&id);
        if new {
            ids.push(id);
        }
        new
    } else {
        let before = ids.len();
        ids.retain(|pinned| *pinned != id);
        ids.len() != before
    };
    if changed {
        room.send_state_event(RoomPinnedEventsEventContent::new(ids.clone()))
            .await
            .map_err(failed)?;
    }
    // Shown at once; the sync brings the state event back a little later.
    local.send_replace(Some(LocalPins {
        ids,
        synced: room.pinned_event_ids(),
    }));
    Ok(())
}

/// The pinned messages, oldest pin first.
pub(super) async fn list(
    room: &Room,
    open: &Timeline,
    local: &Local,
) -> Result<Vec<PinnedMessage>, CoreError> {
    let known = known(room, local.borrow().as_ref());
    let ids = match known {
        Some(ids) => ids,
        None => from_server(room)
            .await
            .map_err(|e| CoreError::network(format!("cannot load the pinned messages: {e}")))?,
    };
    Ok(messages(room, &ids, &Vector::new(), open, &mut HashMap::new()).await)
}

/// The pinned messages, oldest pin first: now, then whenever the pins or the pinned messages
/// change (pins made in other apps or by other people included). Ends when `local` is dropped,
/// i.e. when the timeline closes.
pub(super) fn updates(
    room: Room,
    open: Arc<Timeline>,
    local: &Local,
) -> BoxStream<'static, Vec<PinnedMessage>> {
    let (tx, rx) = mpsc::channel(4);
    let task = runtime::spawn_guarded(follow(
        room,
        open,
        Arc::downgrade(local),
        local.subscribe(),
        tx,
    ));
    // The stream owns the task: dropping it stops the task.
    futures_util::stream::unfold((rx, task), |(mut rx, task)| async move {
        rx.recv().await.map(|pinned| (pinned, (rx, task)))
    })
    .boxed()
}

/// Sends the pinned messages to `tx` now and on every change. `own` and `own_changes` are the
/// user's pin changes; the timeline closed when they are gone.
async fn follow(
    room: Room,
    open: Arc<Timeline>,
    own: Weak<watch::Sender<Option<LocalPins>>>,
    mut own_changes: watch::Receiver<Option<LocalPins>>,
    tx: mpsc::Sender<Vec<PinnedMessage>>,
) {
    let pinned_timeline = match room
        .timeline_builder()
        .with_focus(TimelineFocus::PinnedEvents)
        .track_read_marker_and_receipts(TimelineReadReceiptTracking::Disabled)
        .build()
        .await
    {
        Ok(timeline) => Some(timeline),
        Err(e) => {
            tracing::debug!("no pinned-events timeline: {e}");
            None
        }
    };
    let (mut items, mut diffs) = match &pinned_timeline {
        Some(timeline) => {
            let (items, diffs) = timeline.subscribe().await;
            (items, Some(diffs.boxed()))
        }
        None => (Vector::new(), None),
    };
    let mut info = room.subscribe_info();
    let mut synced = room.pinned_event_ids();
    // The server's list, read once if none has been synced yet.
    let mut server: Option<Vec<OwnedEventId>> = None;
    let mut fetched = HashMap::new();
    let mut sent: Option<Vec<PinnedMessage>> = None;
    loop {
        let known = known(&room, own_changes.borrow_and_update().as_ref());
        let ids = match known {
            Some(ids) => ids,
            None => {
                if server.is_none() {
                    match from_server(&room).await {
                        Ok(ids) => server = Some(ids),
                        Err(e) => tracing::debug!("cannot load the pinned messages: {e}"),
                    }
                }
                server.clone().unwrap_or_default()
            }
        };
        let pinned = messages(&room, &ids, &items, &open, &mut fetched).await;
        fetched.retain(|id, _| ids.contains(id));
        if sent.as_ref() != Some(&pinned) {
            if tx.send(pinned.clone()).await.is_err() {
                return;
            }
            sent = Some(pinned);
        }
        // Wait for a change: of the synced list, by the user here, or of a pinned message.
        loop {
            tokio::select! {
                update = info.next() => {
                    let Some(update) = update else { return };
                    let ids = update.pinned_event_ids();
                    if ids != synced {
                        synced = ids;
                        // A newer list: the user's own change is in it, or was changed since.
                        if let Some(own) = own.upgrade() {
                            own.send_if_modified(|own| own.take().is_some());
                        }
                        break;
                    }
                }
                changed = own_changes.changed() => {
                    if changed.is_err() {
                        return;
                    }
                    break;
                }
                batch = next(&mut diffs) => {
                    match batch {
                        Some(batch) => {
                            for diff in batch {
                                diff.apply(&mut items);
                            }
                            break;
                        }
                        None => diffs = None,
                    }
                }
            }
        }
    }
}

/// The next item of `stream`; never, without one.
async fn next<S: Stream + Unpin>(stream: &mut Option<S>) -> Option<S::Item> {
    match stream {
        Some(stream) => stream.next().await,
        None => future::pending().await,
    }
}

/// The messages pinned as `ids`, in that order: from the pinned-events timeline's `pinned_items`,
/// the open timeline, `fetched` before, or the server (remembered in `fetched`).
async fn messages(
    room: &Room,
    ids: &[OwnedEventId],
    pinned_items: &Vector<Arc<TimelineItem>>,
    open: &Timeline,
    fetched: &mut HashMap<OwnedEventId, PinnedMessage>,
) -> Vec<PinnedMessage> {
    let mut messages = Vec::with_capacity(ids.len());
    let mut missing = Vec::new();
    for id in ids {
        let pinned = pinned_items
            .iter()
            .filter_map(|item| item.as_event())
            .find(|event| event.event_id() == Some(&**id))
            .map(|event| from_item(id, event));
        let found = match pinned {
            Some(pinned) => Some(pinned),
            None => match open.item_by_event_id(id).await {
                Some(event) => Some(from_item(id, &event)),
                None => fetched.get(id).cloned(),
            },
        };
        if found.is_none() {
            missing.push((messages.len(), id.clone()));
        }
        messages.push(found);
    }
    let loaded = future::join_all(missing.iter().map(|(_, id)| fetch(room, id))).await;
    for ((index, id), message) in missing.into_iter().zip(loaded) {
        // Not remembered when unavailable, so it is tried again on the next change.
        if message.body.is_some() {
            fetched.insert(id, message.clone());
        }
        messages[index] = Some(message);
    }
    messages.into_iter().flatten().collect()
}

fn from_item(id: &EventId, event: &EventTimelineItem) -> PinnedMessage {
    PinnedMessage {
        event_id: id.to_string(),
        sender_name: Some(
            convert::display_name(event.sender_profile())
                .unwrap_or_else(|| event.sender().localpart().to_owned()),
        ),
        body: match convert::event_content(event.content()) {
            EventContent::Message { body } => Some(body),
            EventContent::State { .. } => None,
        },
        timestamp_ms: Some(convert::millis(event.timestamp())),
    }
}

/// The pinned message from the event cache or the server; without a body if unavailable.
async fn fetch(room: &Room, id: &EventId) -> PinnedMessage {
    let event = room.load_or_fetch_event(id, None).await.ok();
    let Some(message) = event.as_ref().and_then(super::notify::message_of) else {
        return PinnedMessage {
            event_id: id.to_string(),
            sender_name: None,
            body: None,
            timestamp_ms: None,
        };
    };
    let name = match room.get_member_no_sync(&message.sender).await {
        Ok(Some(member)) => member.display_name().map(ToOwned::to_owned),
        _ => None,
    };
    PinnedMessage {
        event_id: id.to_string(),
        sender_name: Some(name.unwrap_or_else(|| message.sender.localpart().to_owned())),
        body: Some(message.body),
        timestamp_ms: Some(message.timestamp_ms),
    }
}

#[cfg(test)]
mod tests {
    use matrix_sdk::ruma::owned_event_id;

    use super::*;

    fn own_change(ids: &[&OwnedEventId], synced: Option<&[&OwnedEventId]>) -> LocalPins {
        LocalPins {
            ids: ids.iter().map(|id| (*id).clone()).collect(),
            synced: synced.map(|s| s.iter().map(|id| (*id).clone()).collect()),
        }
    }

    #[test]
    fn own_change_counts_until_a_newer_list_is_synced() {
        let (a, b) = (owned_event_id!("$a"), owned_event_id!("$b"));
        let own = own_change(&[&a, &b], Some(&[&a]));
        // Nothing newer synced: the user's change.
        assert_eq!(
            pick(Some(vec![a.clone()]), Some(&own)),
            Some(vec![a.clone(), b.clone()])
        );
        // The sync brought a list (the change itself, or another): it wins.
        assert_eq!(
            pick(Some(vec![b.clone()]), Some(&own)),
            Some(vec![b.clone()])
        );
        // Not synced yet when the change was made, nor since.
        let early = own_change(&[&b], None);
        assert_eq!(pick(None, Some(&early)), Some(vec![b.clone()]));
        assert_eq!(pick(None, None), None);
    }
}
