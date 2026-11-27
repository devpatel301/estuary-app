//! Messaging backends. Each network implements [`Network`] (one signed-in account) and
//! [`NetworkTimeline`], plus [`crate::accounts::Backend`] to restore saved accounts. Everything
//! above this module (the API, and later the unified inbox index) only uses these traits and the
//! unified types in [`crate::api::types`].

mod diff;
pub(crate) mod matrix;
pub(crate) mod whatsapp;

use std::sync::Arc;

use async_trait::async_trait;
use futures_util::stream::BoxStream;
use tokio::sync::watch;

use crate::{
    api::types::{Account, ChatSummary, NetworkKind, TimelineDiff},
    error::CoreError,
};

/// One signed-in account on one network.
#[async_trait]
pub(crate) trait Network: Send + Sync {
    /// The account's local id (see [`crate::accounts`]); part of every [`ChatRef`] it produces.
    ///
    /// [`ChatRef`]: crate::api::types::ChatRef
    fn id(&self) -> &Arc<str>;

    fn kind(&self) -> NetworkKind;

    /// For network-specific API calls (e.g. relinking WhatsApp) on an account from the registry.
    fn as_any(&self) -> &dyn std::any::Any;

    /// The account's description, updated when e.g. its connection state changes.
    fn account(&self) -> watch::Receiver<Account>;

    /// Ends the session on the server (best effort) and stops everything. Local data is then
    /// deleted by the registry.
    async fn sign_out(&self);

    /// Stops syncing and closes connections without ending the session.
    async fn shutdown(&self);

    /// Snapshots of this network's chat list, most recently active first. Yields the current list
    /// immediately, then again on every change.
    fn chats(&self) -> BoxStream<'static, Vec<ChatSummary>>;

    async fn open_timeline(&self, chat_id: &str) -> Result<Arc<dyn NetworkTimeline>, CoreError>;

    /// Opens the existing chat with, or starts a new one for, a network-specific `address`
    /// (Matrix: user ID, room alias/ID or matrix.to link; WhatsApp: phone number, invite link).
    async fn start_chat(&self, address: &str) -> Result<ChatSummary, CoreError>;

    /// Accepts (joins) or declines an invitation to `chat_id`.
    async fn respond_to_invite(&self, chat_id: &str, accept: bool) -> Result<(), CoreError>;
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
