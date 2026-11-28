use std::sync::Arc;

use futures_util::StreamExt;

use super::{
    TaskHandle,
    types::{MediaUpload, TimelineListener, TypingListener},
};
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

    /// Votes in poll `poll_id` for `answers` (ids from `PollAnswer`); replaces an earlier vote.
    pub async fn vote(&self, poll_id: String, answers: Vec<String>) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.vote(&poll_id, answers).await }).await
    }

    /// Ends the user's poll (see `PollInfo::can_end`).
    pub async fn end_poll(&self, poll_id: String) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.end_poll(&poll_id).await }).await
    }

    /// Starts a poll with 2 to 12 answers.
    pub async fn send_poll(
        &self,
        question: String,
        answers: Vec<String>,
        max_selections: u32,
        disclosed: bool,
    ) -> Result<(), CoreError> {
        let answers: Vec<String> = answers
            .into_iter()
            .map(|a| a.trim().to_owned())
            .filter(|a| !a.is_empty())
            .collect();
        if question.trim().is_empty() || !(2..=12).contains(&answers.len()) {
            return Err(CoreError::invalid_argument(
                "a poll needs a question and 2 to 12 answers",
            ));
        }
        let max = max_selections.clamp(1, u32::try_from(answers.len()).unwrap_or(1));
        let inner = self.inner.clone();
        runtime::run(async move {
            inner
                .send_poll(question.trim().to_owned(), answers, max, disclosed)
                .await
        })
        .await
    }

    /// Sends a file the app prepared. Pictures and videos show at once (as being sent).
    pub async fn send_media(&self, upload: MediaUpload) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_media(upload).await }).await
    }

    /// Adds the user's reaction `key` (an emoji) to `event_id`, or removes it if it's there.
    pub async fn toggle_reaction(&self, event_id: String, key: String) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.toggle_reaction(&event_id, &key).await }).await
    }

    /// Replaces the text of the user's message `event_id` (see `TimelineEvent::can_edit`).
    pub async fn edit(&self, event_id: String, body: String) -> Result<(), CoreError> {
        if body.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let inner = self.inner.clone();
        runtime::run(async move { inner.edit(&event_id, body).await }).await
    }

    /// Deletes the user's message `event_id` for everyone (see `TimelineEvent::can_delete`).
    pub async fn delete(&self, event_id: String) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.delete(&event_id).await }).await
    }

    /// Tells the others whether the user is typing. Call with `false` when they stop or send.
    pub async fn set_typing(&self, typing: bool) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.set_typing(typing).await }).await
    }

    /// Streams the names of the others typing in this chat.
    pub fn subscribe_typing(&self, listener: Arc<dyn TypingListener>) -> Arc<TaskHandle> {
        let inner = self.inner.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut typing = inner.typing();
            while let Some(names) = typing.next().await {
                listener.on_typing(names);
            }
        }))
    }
}
