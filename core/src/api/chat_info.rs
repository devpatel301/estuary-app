//! Details of single messages for the chat screen: "Message info" (when a message was sent and
//! edited, who it reached and who read it) and forwarding messages marked as forwarded.

use super::{ChatTimeline, types::ReadReceipt};
use crate::{error::CoreError, runtime};

/// What "Message info" shows about one message ([`ChatTimeline::message_info`]).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MessageInfo {
    /// When it was sent (Unix ms).
    pub sent_ms: u64,
    /// When it was last edited, if it was and the time is known.
    pub edited_ms: Option<u64>,
    /// Who read it, the latest first, with when they read it. Matrix: everyone whose read receipt
    /// is on this message or a later one (the time is when they read up to there), other than the
    /// user and the sender.
    pub read_by: Vec<ReadReceipt>,
    /// Who it reached but who hasn't read it yet, the latest first (WhatsApp, own messages).
    pub delivered_to: Vec<ReadReceipt>,
    /// The network reports who a message reached (WhatsApp, own messages). Matrix doesn't, so
    /// it has no "delivered to".
    pub tracks_delivery: bool,
}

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
    /// `mark_forwarded`, it says "Forwarded": WhatsApp shows it natively, on Matrix only Estuary
    /// does (a custom content key). Files are forwarded with `send_media` and
    /// `MediaUpload::forwarded`.
    pub async fn forward_text(
        &self,
        text: String,
        html: Option<String>,
        mark_forwarded: bool,
    ) -> Result<(), CoreError> {
        if text.trim().is_empty() {
            return Err(CoreError::invalid_argument("message is empty"));
        }
        let html = html.filter(|h| !h.trim().is_empty());
        let inner = self.inner.clone();
        runtime::run(async move { inner.send_forwarded_text(text, html, mark_forwarded).await })
            .await
    }
}
