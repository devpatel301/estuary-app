//! A Matrix room timeline (matrix-sdk-ui) behind [`NetworkTimeline`].

use std::{
    collections::HashSet,
    sync::{Arc, Mutex, PoisonError},
};

use matrix_sdk::Room;

use async_trait::async_trait;
use futures_util::{StreamExt, future, stream, stream::BoxStream};
use matrix_sdk::ruma::{
    EventId, OwnedEventId, OwnedUserId,
    api::client::receipt::create_receipt::v3::ReceiptType,
    events::room::message::{RoomMessageEventContent, RoomMessageEventContentWithoutRelation},
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    timeline::{Timeline, TimelineDetails, TimelineItem},
};

use super::convert::{self, Names};
use crate::{api::types::TimelineDiff, error::CoreError, networks::NetworkTimeline, runtime};

pub(super) struct MatrixTimeline {
    timeline: Arc<Timeline>,
    own: Option<OwnedUserId>,
    /// Replies whose quoted event we already asked the server for.
    fetched: Arc<Mutex<HashSet<OwnedEventId>>>,
    /// Names of people with read receipts, looked up once.
    names: Arc<tokio::sync::Mutex<Names>>,
}

/// Looks up the display names of people whose read receipts are on `items`.
async fn learn_names<'a>(
    room: &Room,
    names: &tokio::sync::Mutex<Names>,
    items: impl IntoIterator<Item = &'a Arc<TimelineItem>>,
) {
    let mut names = names.lock().await;
    for item in items {
        let Some(event) = item.as_event() else {
            continue;
        };
        for user in event.read_receipts().keys() {
            if names.contains_key(user) {
                continue;
            }
            let name = match room.get_member_no_sync(user).await {
                Ok(Some(member)) => member.display_name().map(ToOwned::to_owned),
                _ => None,
            };
            names.insert(
                user.clone(),
                name.unwrap_or_else(|| user.localpart().to_owned()),
            );
        }
    }
}

impl MatrixTimeline {
    pub(super) fn new(timeline: Timeline, own: Option<OwnedUserId>) -> Self {
        Self {
            timeline: Arc::new(timeline),
            own,
            fetched: Arc::default(),
            names: Arc::default(),
        }
    }
}

/// Asks for the quoted event of replies whose quote isn't in the timeline; it arrives as a diff.
fn fetch_quotes<'a>(
    timeline: &Arc<Timeline>,
    fetched: &Mutex<HashSet<OwnedEventId>>,
    items: impl IntoIterator<Item = &'a Arc<TimelineItem>>,
) {
    for item in items {
        let Some(event) = item.as_event() else {
            continue;
        };
        let missing = event
            .content()
            .in_reply_to()
            .is_some_and(|reply| matches!(reply.event, TimelineDetails::Unavailable));
        let Some(id) = event.event_id().filter(|_| missing) else {
            continue;
        };
        if fetched
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .insert(id.to_owned())
        {
            let (timeline, id) = (timeline.clone(), id.to_owned());
            runtime::handle().spawn(async move {
                if let Err(e) = timeline.fetch_details_for_event(&id).await {
                    tracing::debug!("cannot load a quoted message: {e}");
                }
            });
        }
    }
}

fn diff_items(diff: &VectorDiff<Arc<TimelineItem>>) -> Vec<&Arc<TimelineItem>> {
    match diff {
        VectorDiff::Append { values } | VectorDiff::Reset { values } => values.iter().collect(),
        VectorDiff::PushFront { value }
        | VectorDiff::PushBack { value }
        | VectorDiff::Insert { value, .. }
        | VectorDiff::Set { value, .. } => vec![value],
        _ => Vec::new(),
    }
}

#[async_trait]
impl NetworkTimeline for MatrixTimeline {
    async fn subscribe(&self) -> BoxStream<'static, Vec<TimelineDiff>> {
        let (initial, updates) = self.timeline.subscribe().await;
        fetch_quotes(&self.timeline, &self.fetched, initial.iter());
        let room = self.timeline.room().clone();
        learn_names(&room, &self.names, initial.iter()).await;
        let own = self.own.clone();
        let reset = {
            let names = self.names.lock().await;
            TimelineDiff::Reset {
                items: initial
                    .iter()
                    .map(|item| convert::timeline_item(item, own.as_deref(), &names))
                    .collect(),
            }
        };
        let (timeline, fetched, names) = (
            self.timeline.clone(),
            self.fetched.clone(),
            self.names.clone(),
        );
        stream::once(future::ready(vec![reset]))
            .chain(updates.then(move |diffs| {
                let (timeline, fetched, names, room, own) = (
                    timeline.clone(),
                    fetched.clone(),
                    names.clone(),
                    room.clone(),
                    own.clone(),
                );
                async move {
                    for diff in &diffs {
                        fetch_quotes(&timeline, &fetched, diff_items(diff));
                    }
                    // Owned, so nothing borrowed through a fn item is held across the await.
                    let items: Vec<Arc<TimelineItem>> = diffs
                        .iter()
                        .flat_map(|diff| diff_items(diff).into_iter().cloned())
                        .collect();
                    learn_names(&room, &names, items.iter()).await;
                    let names = names.lock().await;
                    diffs
                        .into_iter()
                        .map(|diff| convert::timeline_diff(diff, own.as_deref(), &names))
                        .collect()
                }
            }))
            .boxed()
    }

    async fn paginate_backwards(&self, count: u16) -> Result<bool, CoreError> {
        self.timeline
            .paginate_backwards(count)
            .await
            .map_err(|e| CoreError::network(format!("cannot load older messages: {e}")))
    }

    async fn send_text(&self, body: String) -> Result<(), CoreError> {
        // Queued with a local echo; delivery failures show up as the item's send state.
        self.timeline
            .send(RoomMessageEventContent::text_plain(body).into())
            .await
            .map(|_handle| ())
            .map_err(|e| CoreError::network(format!("cannot send message: {e}")))
    }

    async fn send_reply(&self, body: String, in_reply_to: &str) -> Result<(), CoreError> {
        let target = EventId::parse(in_reply_to)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        self.timeline
            .send_reply(
                RoomMessageEventContentWithoutRelation::text_plain(body),
                target,
            )
            .await
            .map(|_handle| ())
            .map_err(|e| CoreError::network(format!("cannot send reply: {e}")))
    }

    async fn mark_as_read(&self) -> Result<(), CoreError> {
        self.timeline
            .mark_as_read(ReceiptType::Read)
            .await
            .map(|_sent| ())
            .map_err(|e| CoreError::network(format!("cannot send read receipt: {e}")))
    }
}
