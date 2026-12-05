use std::sync::Arc;

use futures_util::StreamExt;

use super::{
    TaskHandle,
    types::{
        EditVersion, MediaUpload, Member, Mention, PinnedListener, PinnedMessage, TimelineListener,
        TypingListener,
    },
};
use crate::{error::CoreError, networks::NetworkTimeline, runtime};

/// Events loaded per backward pagination.
const PAGINATION_EVENTS: u16 = 30;

/// An open chat timeline. Close it (Kotlin `close()`) when the chat screen goes away.
#[derive(uniffi::Object)]
pub struct ChatTimeline {
    /// Also used by the API's other modules (e.g. `chat_info`).
    pub(super) inner: Arc<dyn NetworkTimeline>,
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

    /// Sends a message (Markdown on Matrix). `mentions` are the people tagged in it. It appears
    /// immediately as a local echo.
    pub async fn send_text(&self, body: String, mentions: Vec<Mention>) -> Result<(), CoreError> {
        if body.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_text(body, mentions).await }).await
    }

    /// Sends a reply to the event `in_reply_to`, which quotes it.
    pub async fn send_reply(
        &self,
        body: String,
        in_reply_to: String,
        mentions: Vec<Mention>,
    ) -> Result<(), CoreError> {
        if body.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_reply(body, &in_reply_to, mentions).await }).await
    }

    /// Sends a message whose sending failed again.
    pub async fn retry_send(&self, local_id: String) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.retry_send(&local_id).await }).await
    }

    /// Removes a message whose sending failed.
    pub async fn discard_send(&self, local_id: String) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.discard_send(&local_id).await }).await
    }

    /// Pins or unpins a message for everyone in the chat.
    pub async fn pin(&self, event_id: String, pinned: bool) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.pin(&event_id, pinned).await }).await
    }

    /// The pinned messages.
    pub async fn pinned(&self) -> Result<Vec<PinnedMessage>, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.pinned().await }).await
    }

    /// Streams the pinned messages, oldest pin first: the current ones, then the whole list
    /// again whenever it changes. Matrix follows changes live (pins made in other apps or by
    /// other people, edits and deletions of pinned messages, and `pin` here). Other networks send
    /// the list once: read it again with `pinned` after `pin`.
    pub fn subscribe_pinned(&self, listener: Arc<dyn PinnedListener>) -> Arc<TaskHandle> {
        let inner = self.inner.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            match inner.pinned_updates() {
                Some(mut updates) => {
                    while let Some(pinned) = updates.next().await {
                        listener.on_pinned(pinned);
                    }
                }
                None => match inner.pinned().await {
                    Ok(pinned) => listener.on_pinned(pinned),
                    Err(e) => tracing::debug!("cannot load the pinned messages: {e}"),
                },
            }
        }))
    }

    /// The message's source (JSON), for "view source".
    pub async fn event_source(&self, event_id: String) -> Result<String, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.event_source(&event_id).await }).await
    }

    /// All versions of an edited message, oldest first.
    pub async fn edit_history(&self, event_id: String) -> Result<Vec<EditVersion>, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.edit_history(&event_id).await }).await
    }

    /// Members matching `query` (name or id), for mentions; at most `limit`.
    pub async fn members(&self, query: String, limit: u32) -> Result<Vec<Member>, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.members(&query, limit as usize).await }).await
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

    /// Shares a place (`description`: its name or address, if any).
    pub async fn send_location(
        &self,
        latitude: f64,
        longitude: f64,
        description: Option<String>,
    ) -> Result<(), CoreError> {
        if !(-90.0..=90.0).contains(&latitude) || !(-180.0..=180.0).contains(&longitude) {
            return Err(CoreError::invalid_argument("not a place on Earth"));
        }
        let description = description
            .map(|d| d.trim().to_owned())
            .filter(|d| !d.is_empty());
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_location(latitude, longitude, description).await })
            .await
    }

    /// Replies here (a direct chat) to message `event_id` of group `from_chat`: "Reply
    /// privately" (WhatsApp natively; Matrix in Estuary's format, see the Matrix network).
    pub async fn send_private_reply(
        &self,
        body: String,
        mentions: Vec<Mention>,
        from_chat: String,
        event_id: String,
    ) -> Result<(), CoreError> {
        let body = body.trim().to_owned();
        if body.is_empty() {
            return Err(CoreError::invalid_argument("nothing to send"));
        }
        let inner = self.inner.clone();
        runtime::run(async move {
            inner
                .send_private_reply(body, mentions, from_chat, event_id)
                .await
        })
        .await
    }

    /// Image packs usable here (Matrix custom stickers and emoji).
    pub async fn image_packs(&self) -> Result<Vec<super::types::ImagePack>, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.image_packs().await }).await
    }

    /// Sends a sticker from an image pack.
    pub async fn send_sticker(&self, image: super::types::PackImage) -> Result<(), CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_sticker(image).await }).await
    }

    /// Shares a contact: `name` and their `phones`.
    pub async fn send_contact(&self, name: String, phones: Vec<String>) -> Result<(), CoreError> {
        let phones: Vec<String> = phones
            .into_iter()
            .map(|p| p.trim().to_owned())
            .filter(|p| !p.is_empty())
            .collect();
        let name = match name.trim() {
            "" => phones
                .first()
                .cloned()
                .ok_or_else(|| CoreError::invalid_argument("a contact needs a name or a number"))?,
            name => name.to_owned(),
        };
        let vcard = crate::vcard::build(&name, &phones);
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_contact(name, vcard).await }).await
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
    pub async fn edit(
        &self,
        event_id: String,
        body: String,
        mentions: Vec<Mention>,
    ) -> Result<(), CoreError> {
        if body.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let inner = self.inner.clone();
        runtime::run(async move { inner.edit(&event_id, body, mentions).await }).await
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
