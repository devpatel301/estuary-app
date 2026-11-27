//! Unified, network-agnostic types. The UI only ever sees these, never backend types.
//!
//! Human-readable text for structured values (state changes, media kinds, …) is produced in
//! Kotlin from string resources, so it can be localised; the core only sends data.

/// Which network a chat or account belongs to.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum NetworkKind {
    Matrix,
    WhatsApp,
}

/// Identifies a chat across all networks.
#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Record)]
pub struct ChatRef {
    pub network: NetworkKind,
    /// Network-specific id (a Matrix room id, a WhatsApp JID).
    pub id: String,
}

/// One row of the unified inbox.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChatSummary {
    pub chat: ChatRef,
    pub name: String,
    /// Network-specific avatar reference (Matrix: `mxc://…`). Not downloadable yet (milestone 6).
    pub avatar_url: Option<String>,
    pub is_direct: bool,
    /// Time of the latest event, if known.
    pub last_activity_ms: Option<u64>,
    pub unread_count: u32,
    pub mention_count: u32,
    pub is_marked_unread: bool,
    pub preview: Option<ChatPreview>,
}

/// The latest event of a chat, for the inbox row.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChatPreview {
    pub sender_name: Option<String>,
    pub is_own: bool,
    pub content: EventContent,
}

/// Signed-in accounts; emitted again whenever any of them changes.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Accounts {
    pub matrix: Option<MatrixAccount>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MatrixAccount {
    pub user_id: String,
    pub device_id: String,
    pub homeserver_url: String,
    pub connection: ConnectionState,
}

/// Health of a network's live connection.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum ConnectionState {
    Connecting,
    Connected,
    /// No connectivity; the core retries by itself.
    Offline,
    Error {
        message: String,
    },
}

/// What a homeserver supports, from [`crate::api::MatrixLogin::homeserver`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MatrixHomeserver {
    pub url: String,
    pub supports_password: bool,
    /// OAuth 2.0 via the Matrix Authentication Service (MAS).
    pub supports_oauth: bool,
}

// --- Timeline ----------------------------------------------------------------------------------

/// One entry of a chat timeline.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TimelineItem {
    /// Stable across updates of the same item; use as the list key.
    pub id: String,
    pub content: TimelineItemContent,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TimelineItemContent {
    Event {
        event: TimelineEvent,
    },
    DateDivider {
        timestamp_ms: u64,
    },
    ReadMarker,
    /// The very beginning of the chat; no more history to load.
    TimelineStart,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TimelineEvent {
    /// Network event id; `None` while a local message is still being sent.
    pub event_id: Option<String>,
    pub sender_id: String,
    pub sender_name: Option<String>,
    pub is_own: bool,
    pub timestamp_ms: u64,
    pub content: EventContent,
    pub is_edited: bool,
    pub send_state: SendState,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum EventContent {
    Message { body: MessageBody },
    State { change: StateChange },
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum MessageBody {
    Text {
        text: String,
    },
    Emote {
        text: String,
    },
    Notice {
        text: String,
    },
    /// Media is shown as a placeholder until milestone 6. `caption` is the body/filename.
    Media {
        kind: MediaKind,
        caption: String,
    },
    Poll {
        question: String,
    },
    Redacted,
    UnableToDecrypt,
    Unsupported {
        event_type: String,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MediaKind {
    Image,
    Video,
    Audio,
    File,
    Sticker,
    Location,
}

/// A change of room or member state, rendered as a one-line notice.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum StateChange {
    Membership {
        user: String,
        change: MembershipChange,
    },
    DisplayNameChanged {
        user: String,
        new_name: Option<String>,
    },
    AvatarChanged {
        user: String,
    },
    RoomCreated,
    RoomNameChanged {
        name: Option<String>,
    },
    RoomTopicChanged {
        topic: Option<String>,
    },
    RoomAvatarChanged,
    EncryptionEnabled,
    Call,
    Other {
        event_type: String,
    },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MembershipChange {
    Joined,
    Left,
    Invited,
    InvitationAccepted,
    InvitationRejected,
    InvitationRevoked,
    Kicked,
    Banned,
    Unbanned,
    Knocked,
    Other,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum SendState {
    Sent,
    Sending,
    Failed { error: String },
}

/// Incremental change to a timeline's list of items. Apply in order.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TimelineDiff {
    Reset { items: Vec<TimelineItem> },
    Append { items: Vec<TimelineItem> },
    PushFront { item: TimelineItem },
    PushBack { item: TimelineItem },
    PopFront,
    PopBack,
    Insert { index: u32, item: TimelineItem },
    Set { index: u32, item: TimelineItem },
    Remove { index: u32 },
    Truncate { length: u32 },
    Clear,
}

// --- Listeners (implemented in Kotlin) ---------------------------------------------------------
// All are called on core runtime threads: implementations must return quickly and never block.

#[uniffi::export(foreign)]
pub trait AccountsListener: Send + Sync {
    fn on_accounts(&self, accounts: Accounts);
}

/// Receives the full, merged chat list (most recently active first) on every change.
#[uniffi::export(foreign)]
pub trait ChatListListener: Send + Sync {
    fn on_chats(&self, chats: Vec<ChatSummary>);
}

#[uniffi::export(foreign)]
pub trait TimelineListener: Send + Sync {
    fn on_diffs(&self, diffs: Vec<TimelineDiff>);
}
