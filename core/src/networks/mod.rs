//! Messaging backends. Each network implements [`Network`] and [`NetworkTimeline`]; everything
//! above this module (the API, and later the unified inbox index) only uses these traits and the
//! unified types in [`crate::api::types`].

pub(crate) mod matrix;

use std::sync::Arc;

use async_trait::async_trait;
use futures_util::stream::BoxStream;

use crate::{
    api::types::{ChatSummary, NetworkKind, TimelineDiff},
    error::CoreError,
};

#[async_trait]
pub(crate) trait Network: Send + Sync {
    fn kind(&self) -> NetworkKind;

    /// Snapshots of this network's chat list, most recently active first. Yields the current list
    /// immediately, then again on every change.
    fn chats(&self) -> BoxStream<'static, Vec<ChatSummary>>;

    async fn open_timeline(&self, chat_id: &str) -> Result<Arc<dyn NetworkTimeline>, CoreError>;

    /// Opens the existing chat with, or starts a new one for, a network-specific `address`
    /// (Matrix: user ID, room alias/ID or matrix.to link; WhatsApp: phone number, invite link).
    async fn start_chat(&self, address: &str) -> Result<ChatSummary, CoreError>;
}

#[async_trait]
pub(crate) trait NetworkTimeline: Send + Sync {
    /// Starts with a `Reset` holding the current items, followed by incremental diffs.
    async fn subscribe(&self) -> BoxStream<'static, Vec<TimelineDiff>>;

    /// Loads up to `count` older events. Returns `true` once the start of the chat is reached.
    async fn paginate_backwards(&self, count: u16) -> Result<bool, CoreError>;

    async fn send_text(&self, body: String) -> Result<(), CoreError>;

    /// Marks everything currently in the timeline as read.
    async fn mark_as_read(&self) -> Result<(), CoreError>;
}
