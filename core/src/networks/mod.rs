//! Messaging backends. Each network implements [`Network`] (one signed-in account) and
//! [`NetworkTimeline`], plus [`crate::accounts::Backend`] to restore saved accounts. Everything
//! above this module (the API and the inbox index) only uses these traits and the unified types in
//! [`crate::api::types`].

mod diff;
pub(crate) mod matrix;
pub(crate) mod whatsapp;

use std::sync::Arc;

use async_trait::async_trait;
use futures_util::{StreamExt, stream::BoxStream};
use tokio::sync::watch;

use crate::{
    api::types::{
        Account, ChatSummary, DirectoryPage, IncomingMessage, MediaUpload, NetworkKind, NewRoom,
        PersonResult, SpaceChildren, TimelineDiff,
    },
    error::CoreError,
    search::{MessageMatch, MessageQuery},
};

/// A space as a network reports it; [`crate::inbox`] turns it into a
/// [`crate::api::types::SpaceSummary`].
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct NetworkSpace {
    pub(crate) id: String,
    pub(crate) name: String,
    pub(crate) avatar_url: Option<String>,
    pub(crate) member_count: u64,
    /// Chats and spaces in the space: direct children for top-level spaces, all descendants for
    /// sub-spaces.
    pub(crate) children: Vec<String>,
    pub(crate) is_top_level: bool,
}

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

    /// Snapshots of all of this account's chats (joined ones and invitations), in any order.
    /// Yields the current list as soon as it is loaded, then again on every change. Every
    /// snapshot is complete: chats missing from it are gone.
    fn chats(&self) -> BoxStream<'static, Vec<ChatSummary>>;

    /// Snapshots of this account's spaces, like [`Self::chats`]. Networks without spaces yield
    /// nothing.
    fn spaces(&self) -> BoxStream<'static, Vec<NetworkSpace>> {
        futures_util::stream::empty().boxed()
    }

    /// The bytes of a message's file or thumbnail (`source` from [`MediaInfo`]).
    ///
    /// [`MediaInfo`]: crate::api::types::MediaInfo
    async fn load_media(&self, _source: &str) -> Result<Vec<u8>, CoreError> {
        Err(CoreError::unsupported("files can't be downloaded here"))
    }

    /// A small avatar image for `avatar` (a chat's or person's `avatar_url`), `None` if they have
    /// none.
    async fn load_avatar(&self, _avatar: &str) -> Result<Option<Vec<u8>>, CoreError> {
        Ok(None)
    }

    /// Whether the chat is muted (no notifications).
    async fn is_muted(&self, _chat_id: &str) -> Result<bool, CoreError> {
        Ok(false)
    }

    /// Mutes or unmutes the chat, on the server / phone so other apps follow.
    async fn set_muted(&self, _chat_id: &str, _muted: bool) -> Result<(), CoreError> {
        Err(CoreError::unsupported("muting isn't supported here"))
    }

    /// New messages from others to notify, as they arrive (never history).
    fn incoming(&self) -> BoxStream<'static, IncomingMessage> {
        futures_util::stream::empty().boxed()
    }

    /// The device's network changed: reconnect now instead of waiting for a timeout or backoff.
    async fn reconnect(&self) {}

    /// Messages whose text matches `query`, newest first. Networks without a message index find
    /// nothing.
    async fn search_messages(&self, _query: &MessageQuery) -> Result<Vec<MessageMatch>, CoreError> {
        Ok(Vec::new())
    }

    async fn open_timeline(&self, chat_id: &str) -> Result<Arc<dyn NetworkTimeline>, CoreError>;

    /// Opens the existing chat with, or starts a new one for, a network-specific `address`
    /// (Matrix: user ID, room alias/ID or matrix.to link; WhatsApp: phone number, invite link).
    async fn start_chat(&self, address: &str) -> Result<ChatSummary, CoreError>;

    /// Accepts (joins) or declines an invitation to `chat_id`.
    async fn respond_to_invite(&self, chat_id: &str, accept: bool) -> Result<(), CoreError>;

    /// Marks a chat as a favourite (Matrix tag, WhatsApp pin) or not.
    async fn set_favourite(&self, _chat_id: &str, _favourite: bool) -> Result<(), CoreError> {
        Err(CoreError::unsupported("not available on this network"))
    }

    /// Marks a chat as low priority (Matrix tag, WhatsApp archive) or not.
    async fn set_low_priority(&self, _chat_id: &str, _low: bool) -> Result<(), CoreError> {
        Err(CoreError::unsupported("not available on this network"))
    }

    /// Browses the rooms and sub-spaces of a space, joined or not.
    async fn open_space(&self, _space_id: &str) -> Result<Arc<dyn NetworkSpaceView>, CoreError> {
        Err(CoreError::unsupported("this network has no spaces"))
    }

    /// People matching `query` to start a chat with (directory, contacts).
    async fn search_people(&self, _query: &str) -> Result<Vec<PersonResult>, CoreError> {
        Ok(Vec::new())
    }

    /// Creates a room or group (or a space / community) and returns it.
    async fn create_room(&self, _room: NewRoom) -> Result<ChatSummary, CoreError> {
        Err(CoreError::unsupported("not available on this network"))
    }

    /// Searches a public room directory (`server`, or the account's own).
    async fn search_directory(
        &self,
        _term: Option<String>,
        _server: Option<String>,
        _since: Option<String>,
    ) -> Result<DirectoryPage, CoreError> {
        Err(CoreError::unsupported("this network has no room directory"))
    }
}

/// The children of one space, loaded a page at a time.
#[async_trait]
pub(crate) trait NetworkSpaceView: Send + Sync {
    /// The children so far: now, and on every change.
    fn subscribe(&self) -> BoxStream<'static, SpaceChildren>;

    /// Loads more children, if there are more.
    async fn load_more(&self) -> Result<(), CoreError>;

    /// Joins child `chat_id` and returns it as a chat.
    async fn join(&self, chat_id: &str) -> Result<ChatSummary, CoreError>;
}

#[async_trait]
pub(crate) trait NetworkTimeline: Send + Sync {
    /// Starts with a `Reset` holding the current items, followed by incremental diffs.
    async fn subscribe(&self) -> BoxStream<'static, Vec<TimelineDiff>>;

    /// Loads up to `count` older events. Returns `true` once the start of the chat is reached.
    async fn paginate_backwards(&self, count: u16) -> Result<bool, CoreError>;

    async fn send_text(&self, body: String) -> Result<(), CoreError>;

    /// Sends `body` as a reply to event `in_reply_to`.
    async fn send_reply(&self, body: String, in_reply_to: &str) -> Result<(), CoreError>;

    /// Marks everything currently in the timeline as read.
    async fn mark_as_read(&self) -> Result<(), CoreError>;

    /// Votes in poll `poll_id` for `answers` (answer ids), replacing the user's earlier vote.
    async fn vote(&self, poll_id: &str, answers: Vec<String>) -> Result<(), CoreError>;

    /// Ends the user's poll `poll_id`.
    async fn end_poll(&self, _poll_id: &str) -> Result<(), CoreError> {
        Err(CoreError::unsupported("polls can't be ended here"))
    }

    /// Starts a poll.
    async fn send_poll(
        &self,
        question: String,
        answers: Vec<String>,
        max_selections: u32,
        disclosed: bool,
    ) -> Result<(), CoreError>;

    /// Sends a file (picture, video, voice note, document).
    async fn send_media(&self, upload: MediaUpload) -> Result<(), CoreError>;

    /// Adds the user's reaction `key` to `event_id`, or takes it back if it is there.
    async fn toggle_reaction(&self, event_id: &str, key: &str) -> Result<(), CoreError>;

    /// Replaces the text of the user's message `event_id`.
    async fn edit(&self, event_id: &str, body: String) -> Result<(), CoreError>;

    /// Deletes the user's message `event_id` for everyone.
    async fn delete(&self, event_id: &str) -> Result<(), CoreError>;

    /// Tells the others whether the user is typing.
    async fn set_typing(&self, typing: bool) -> Result<(), CoreError>;

    /// Names of the others typing, whenever that changes.
    fn typing(&self) -> BoxStream<'static, Vec<String>>;
}
