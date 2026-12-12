//! What "Message info" shows about a message. The API is in estuary-core's `api/chat_info.rs`.

use super::types::ReadReceipt;

/// What "Message info" shows about one message ([`ChatTimeline::message_info`]).
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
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
    /// Matrix: the user could read this message only because someone shared the room's earlier
    /// messages with them when they were invited (MSC4268); this is who (a name, else a user id).
    #[uniffi(default = None)]
    pub history_shared_by: Option<String>,
}
