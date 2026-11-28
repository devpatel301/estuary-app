use std::sync::Arc;

use futures_util::StreamExt;

use super::{TaskHandle, types::TimelineListener};
use crate::{error::CoreError, networks::NetworkTimeline, runtime};

/// Events loaded per backward pagination.
const PAGINATION_EVENTS: u16 = 30;

/// An open chat timeline. Close it (Kotlin `close()`) when the chat screen goes away.
#[derive(uniffi::Object)]
pub struct ChatTimeline {
    inner: Arc<dyn NetworkTimeline>,
}

impl ChatTimeline {
    pub(crate) fn new(inner: Arc<dyn NetworkTimeline>) -> Arc<Self> {
        Arc::new(Self { inner })
    }
}

#[uniffi::export]
impl ChatTimeline {
    /// Streams the items: first a `Reset` with the current items, then incremental diffs.
    pub fn subscribe(&self, listener: Arc<dyn TimelineListener>) -> Arc<TaskHandle> {
        let inner = self.inner.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut updates = inner.subscribe().await;
            while let Some(diffs) = updates.next().await {
                listener.on_diffs(diffs);
            }
        }))
    }

    /// Loads older messages. Returns `true` once the start of the chat has been reached.
    pub async fn paginate_backwards(&self) -> Result<bool, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.paginate_backwards(PAGINATION_EVENTS).await }).await
    }

    /// Sends a plain-text message. It appears immediately as a local echo.
    pub async fn send_text(&self, body: String) -> Result<(), CoreError> {
        if body.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_text(body).await }).await
    }

    /// Sends a plain-text reply to the event `in_reply_to`, which quotes it.
    pub async fn send_reply(&self, body: String, in_reply_to: String) -> Result<(), CoreError> {
        if body.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_reply(body, &in_reply_to).await }).await
    }

    pub async fn mark_as_read(&self) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.mark_as_read().await }).await
    }
}
