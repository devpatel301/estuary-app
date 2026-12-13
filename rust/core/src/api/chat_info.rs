//! Details of single messages for the chat screen: "Message info" (when a message was sent and
//! edited, who it reached and who read it) and forwarding messages marked as forwarded.

pub use estuary_base::api::chat_info::MessageInfo;

use super::{ChatTimeline, types::ForwardSource};
use crate::{error::CoreError, runtime};

#[uniffi::export]
impl ChatTimeline {
    /// When message `event_id` was sent and edited, and who received and read it. For the user's
    /// own messages; on Matrix also for others' (read receipts only).
    pub async fn message_info(&self, event_id: String) -> Result<MessageInfo, CoreError> {
        let inner = self.inner.clone();
        runtime::run(async move { inner.message_info(&event_id).await }).await
    }

    /// Sends a copy of a text message from another chat: `text`, with its formatting as `html`
    /// if it has any (the message's `html`; used where the network supports it). With
    /// `mark_forwarded`, it says "Forwarded": WhatsApp natively; on Matrix as MSC4553 (as
    /// Extera does), with the original (`source`: the message forwarded) when it is a Matrix
    /// message this account can read, so clients can show where it came from. Files are
    /// forwarded with `send_media` and `MediaUpload::forwarded` / `forward_source`.
    #[uniffi::method(default(source = None))]
    pub async fn forward_text(
        &self,
        text: String,
        html: Option<String>,
        mark_forwarded: bool,
        source: Option<ForwardSource>,
    ) -> Result<(), CoreError> {
        if text.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let html = html.filter(|h| !h.trim().is_empty());
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_forward(text, html, mark_forwarded, source).await })
            .await
    }
}
