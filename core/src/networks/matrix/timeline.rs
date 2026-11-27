//! A Matrix room timeline (matrix-sdk-ui) behind [`NetworkTimeline`].

use async_trait::async_trait;
use futures_util::{StreamExt, future, stream, stream::BoxStream};
use matrix_sdk::ruma::{
    api::client::receipt::create_receipt::v3::ReceiptType,
    events::room::message::RoomMessageEventContent,
};
use matrix_sdk_ui::timeline::Timeline;

use super::convert;
use crate::{api::types::TimelineDiff, error::CoreError, networks::NetworkTimeline};

pub(super) struct MatrixTimeline {
    timeline: Timeline,
}

impl MatrixTimeline {
    pub(super) fn new(timeline: Timeline) -> Self {
        Self { timeline }
    }
}

#[async_trait]
impl NetworkTimeline for MatrixTimeline {
    async fn subscribe(&self) -> BoxStream<'static, Vec<TimelineDiff>> {
        let (initial, updates) = self.timeline.subscribe().await;
        let reset = TimelineDiff::Reset {
            items: initial.iter().map(convert::timeline_item).collect(),
        };
        stream::once(future::ready(vec![reset]))
            .chain(updates.map(|diffs| diffs.into_iter().map(convert::timeline_diff).collect()))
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

    async fn mark_as_read(&self) -> Result<(), CoreError> {
        self.timeline
            .mark_as_read(ReceiptType::Read)
            .await
            .map(|_sent| ())
            .map_err(|e| CoreError::network(format!("cannot send read receipt: {e}")))
    }
}
