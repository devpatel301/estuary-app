//! Unified, network-agnostic types. The UI only ever sees these, never backend types.
//!
//! Human-readable text for structured values (state changes, media kinds, …) is produced in
//! Kotlin from string resources, so it can be localised; the core only sends data.

/// Which network a chat or account belongs to.
#[derive(
    Debug, Clone, Copy, PartialEq, Eq, Hash, serde::Serialize, serde::Deserialize, uniffi::Enum,
)]
#[serde(rename_all = "snake_case")]
pub enum NetworkKind {
    Matrix,
    WhatsApp,
}

/// Identifies a chat across all accounts.
#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Record)]
pub struct ChatRef {
    /// The local id of the account the chat belongs to ([`Account::id`]).
    pub account_id: String,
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
    /// Matrix: the favourite tag. WhatsApp: pinned.
    pub is_favourite: bool,
    /// Matrix: the low-priority tag. WhatsApp: archived.
    pub is_low_priority: bool,
    pub preview: Option<ChatPreview>,
    /// Set while this is an invitation the user hasn't accepted or declined yet.
    pub invite: Option<ChatInvite>,
}

/// A group of chats: a Matrix space (WhatsApp communities may follow).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SpaceSummary {
    /// The space itself (a Matrix room id).
    pub space: ChatRef,
    pub name: String,
    pub avatar_url: Option<String>,
    pub member_count: u64,
    /// Ids of the chats and spaces in the space (direct children for top-level spaces, all
    /// descendants for sub-spaces), of the same account, joined or not.
    pub chat_ids: Vec<String>,
    /// How many of those are chats the user has joined.
    pub joined_chat_count: u32,
    /// `false` for a space inside another space.
    pub is_top_level: bool,
}

/// Who invited the user to a chat.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct ChatInvite {
    pub inviter_id: Option<String>,
    pub inviter_name: Option<String>,
}

/// The latest event of a chat, for the inbox row.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct ChatPreview {
    pub sender_name: Option<String>,
    pub is_own: bool,
    pub content: EventContent,
}

/// A signed-in account. There can be several per network.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Account {
    /// Stable local id, chosen when the account was added.
    pub id: String,
    pub network: NetworkKind,
    /// The account's address on its network: a Matrix user ID, or a WhatsApp phone number in
    /// international format (`+…`).
    pub user_id: String,
    /// The user's own display name / WhatsApp push name, when known.
    pub display_name: Option<String>,
    pub connection: ConnectionState,
    pub details: AccountDetails,
}

/// Network-specific facts about an account, for the settings screen.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum AccountDetails {
    Matrix {
        device_id: String,
        homeserver_url: String,
    },
    WhatsApp {
        /// This linked device's number on the account (the phone itself is device 0).
        device_id: u32,
    },
}

/// Health of a network's live connection.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum ConnectionState {
    Connecting,
    Connected,
    /// No connectivity; the core retries by itself.
    Offline,
    /// The network ended the session (e.g. WhatsApp unlinked this device). Nothing is retried;
    /// the user signs in (relinks) again. Stored chats are kept.
    SignedOut {
        message: String,
    },
    Error {
        message: String,
    },
}

/// A QR code as a square of modules, row by row; `true` is a dark module. Draw it with a quiet
/// zone of four modules around it.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct QrMatrix {
    pub size: u32,
    pub modules: Vec<bool>,
}

/// Progress of linking a WhatsApp account, from [`crate::api::EstuaryCore::whatsapp_begin_link`].
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum WhatsAppLinkEvent {
    /// Scan with WhatsApp on the phone: Settings › Linked devices › Link a device. A fresh code
    /// replaces this one when it expires.
    QrCode { qr: QrMatrix, expires_in_ms: u64 },
    /// The phone accepted; Estuary is finishing the setup.
    Pairing,
    /// Done: the account has been added.
    Linked { account: Account },
    /// Linking stopped. Start again with a new link.
    Failed { message: String },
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

// UniFFI can't box enum fields; items are short-lived, so the size difference is harmless.
#[allow(clippy::large_enum_variant)]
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
    /// The message this one replies to.
    pub in_reply_to: Option<ReplyPreview>,
    /// Whether [`crate::api::ChatTimeline::send_reply`] can quote this event.
    pub can_reply: bool,
    /// Others whose latest read message this is, most recent first.
    pub read_by: Vec<ReadReceipt>,
    /// Reactions, one group per emoji, in the order they were first given.
    pub reactions: Vec<ReactionGroup>,
    /// The user can change its text ([`crate::api::ChatTimeline::edit`]).
    pub can_edit: bool,
    /// The user can delete it for everyone ([`crate::api::ChatTimeline::delete`]).
    pub can_delete: bool,
    /// The sender's avatar, for [`crate::api::EstuaryCore::load_avatar`].
    pub sender_avatar: Option<String>,
}

/// Everyone who reacted with one emoji.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ReactionGroup {
    pub key: String,
    pub count: u32,
    /// Names of who reacted.
    pub senders: Vec<String>,
    /// The user is one of them.
    pub is_own: bool,
}

/// Told who else is typing in a chat (names), whenever it changes.
#[uniffi::export(foreign)]
pub trait TypingListener: Send + Sync {
    fn on_typing(&self, names: Vec<String>);
}

/// Someone who has read up to a message.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ReadReceipt {
    pub user_id: String,
    pub name: Option<String>,
    pub timestamp_ms: Option<u64>,
}

/// The message a reply quotes, as far as it is known.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ReplyPreview {
    pub event_id: String,
    pub sender_id: Option<String>,
    pub sender_name: Option<String>,
    pub is_own: bool,
    /// `None` while the quoted message hasn't been loaded (or can't be).
    pub content: Option<EventContent>,
}

#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
pub enum EventContent {
    Message { body: MessageBody },
    State { change: StateChange },
}

#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
pub enum MessageBody {
    /// `html`: formatting as a safe HTML subset (sanitized; never scripts or arbitrary tags),
    /// when the message has any. Otherwise show `text` (with links made clickable).
    Text {
        text: String,
        #[serde(default)]
        html: Option<String>,
    },
    Emote {
        text: String,
        #[serde(default)]
        html: Option<String>,
    },
    Notice {
        text: String,
        #[serde(default)]
        html: Option<String>,
    },
    /// A file. `caption` is the text sent with it (may be empty); `media` says how to fetch it.
    Media {
        kind: MediaKind,
        caption: String,
        #[serde(default)]
        media: Option<MediaInfo>,
    },
    Poll {
        question: String,
        #[serde(default)]
        poll: Option<PollInfo>,
    },
    Redacted,
    UnableToDecrypt,
    Unsupported {
        event_type: String,
    },
}

/// A file to send, prepared by the app (compressed, with a JPEG thumbnail for pictures and
/// videos).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MediaUpload {
    pub path: String,
    /// The name shown to others.
    pub filename: String,
    pub mimetype: String,
    pub kind: MediaKind,
    #[uniffi(default = None)]
    pub caption: Option<String>,
    #[uniffi(default = None)]
    pub width: Option<u32>,
    #[uniffi(default = None)]
    pub height: Option<u32>,
    #[uniffi(default = None)]
    pub duration_ms: Option<u64>,
    #[uniffi(default = false)]
    pub is_voice: bool,
    /// Voice note loudness, 0.0 to 1.0 (about 64 samples).
    pub waveform: Vec<f32>,
    #[uniffi(default = None)]
    pub thumbnail_path: Option<String>,
    #[uniffi(default = None)]
    pub thumbnail_width: Option<u32>,
    #[uniffi(default = None)]
    pub thumbnail_height: Option<u32>,
    /// Event id of the message this replies to.
    #[uniffi(default = None)]
    pub reply_to: Option<String>,
}

/// A poll's answers and votes.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct PollInfo {
    pub answers: Vec<PollAnswer>,
    /// How many answers one person may pick.
    pub max_selections: u32,
    /// Votes are visible before the poll ends.
    pub disclosed: bool,
    /// How many people voted.
    pub voters: u32,
    pub ended: bool,
    /// The user may end it (their own poll, still open).
    pub can_end: bool,
}

#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct PollAnswer {
    /// What to pass to `ChatTimeline::vote`.
    pub id: String,
    pub text: String,
    pub votes: u32,
    /// The user picked it.
    pub is_own_vote: bool,
}

/// What the app needs to show and fetch a message's file. `source` and `thumbnail` are opaque:
/// pass them to [`crate::api::EstuaryCore::load_media`] with the chat's account id.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Record)]
pub struct MediaInfo {
    pub source: String,
    pub thumbnail: Option<String>,
    pub mimetype: Option<String>,
    pub filename: Option<String>,
    pub size: Option<u64>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub duration_ms: Option<u64>,
    /// A voice message (recorded in the app) rather than an audio file.
    pub is_voice: bool,
    /// Loudness samples of a voice message, 0.0 to 1.0.
    pub waveform: Vec<f32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
pub enum MediaKind {
    Image,
    Video,
    Audio,
    File,
    Sticker,
    Location,
}

/// A change of room or member state, rendered as a one-line notice.
#[derive(Debug, Clone, PartialEq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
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

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize, uniffi::Enum)]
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

// --- Inbox and search --------------------------------------------------------------------------

/// Direct chats or groups, for [`InboxQuery::kind`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ChatKind {
    People,
    Groups,
}

/// Which chats an inbox subscription shows. All conditions apply together.
#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct InboxQuery {
    /// Only chats of this network.
    #[uniffi(default = None)]
    pub network: Option<NetworkKind>,
    /// Only chats with unread messages, chats marked unread, and invitations.
    #[uniffi(default = false)]
    pub unread_only: bool,
    /// Only direct chats, or only groups.
    #[uniffi(default = None)]
    pub kind: Option<ChatKind>,
    #[uniffi(default = false)]
    pub favourites_only: bool,
    #[uniffi(default = false)]
    pub low_priority_only: bool,
    #[uniffi(default = false)]
    pub invites_only: bool,
    /// Only chats in this space (see [`SpaceSummary::chat_ids`]).
    #[uniffi(default = None)]
    pub space: Option<ChatRef>,
    /// Only chats of this account.
    #[uniffi(default = None)]
    pub account_id: Option<String>,
    /// Only these chats (e.g. a space's direct children).
    #[uniffi(default = None)]
    pub chat_ids: Option<Vec<String>>,
    /// Only chats whose name contains this, ignoring case and accents (WhatsApp chats also by
    /// phone number).
    #[uniffi(default = None)]
    pub name: Option<String>,
}

/// The first chats matching an [`InboxQuery`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct InboxPage {
    /// Invitations first, then the most recently active first.
    pub chats: Vec<ChatSummary>,
    /// How many chats match in total; more than `chats` holds when the page is limited.
    pub total: u32,
}

/// Whether the user is in a chat listed in a space.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Membership {
    Joined,
    Invited,
    NotJoined,
}

/// A room or sub-space inside a space, joined or not.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SpaceChild {
    pub chat: ChatRef,
    pub name: String,
    pub topic: Option<String>,
    pub avatar_url: Option<String>,
    pub member_count: u64,
    pub is_space: bool,
    /// Rooms in it, for sub-spaces.
    pub children_count: u64,
    pub membership: Membership,
}

/// The children of a space loaded so far.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SpaceChildren {
    pub children: Vec<SpaceChild>,
    pub loading: bool,
    /// All children are loaded.
    pub complete: bool,
}

/// Someone to start a chat with, from [`crate::api::EstuaryCore::search_people`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PersonResult {
    pub account_id: String,
    pub network: NetworkKind,
    /// What to pass to `start_chat`: a Matrix user ID or a phone number.
    pub address: String,
    pub display_name: Option<String>,
    pub avatar_url: Option<String>,
}

/// A room or group to create.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NewRoom {
    pub name: String,
    #[uniffi(default = None)]
    pub topic: Option<String>,
    /// Matrix: anyone can join and it is listed in the server's directory.
    #[uniffi(default = false)]
    pub is_public: bool,
    /// Matrix: the local part of a public address (`#name:server`).
    #[uniffi(default = None)]
    pub address: Option<String>,
    /// A Matrix space, or a WhatsApp community.
    #[uniffi(default = false)]
    pub is_space: bool,
    /// People to invite (Matrix user IDs, phone numbers).
    #[uniffi(default = [])]
    pub invite: Vec<String>,
}

/// A public room in a Matrix server's room directory.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DirectoryRoom {
    pub id: String,
    pub alias: Option<String>,
    pub name: Option<String>,
    pub topic: Option<String>,
    pub avatar_url: Option<String>,
    pub member_count: u64,
    pub is_space: bool,
    /// The server whose directory listed it; join through it.
    pub server: String,
}

/// One page of a room directory search.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DirectoryPage {
    pub rooms: Vec<DirectoryRoom>,
    /// Pass as `since` for the next page; `None` at the end.
    pub next_batch: Option<String>,
}

/// A piece of a search result's text; `highlighted` parts matched the search.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TextSpan {
    pub text: String,
    pub highlighted: bool,
}

/// A message found by [`crate::api::EstuaryCore::search_messages`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MessageSearchHit {
    pub chat: ChatSummary,
    pub event_id: String,
    pub sender_id: String,
    pub sender_name: Option<String>,
    pub is_own: bool,
    pub timestamp_ms: u64,
    /// The part of the message around the matched words (on one line).
    pub snippet: Vec<TextSpan>,
}

/// One page of message search results, newest first.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MessageSearchPage {
    pub hits: Vec<MessageSearchHit>,
    /// Pass as `before_ms` for the next (older) page; `None` when there are no more.
    pub next_before_ms: Option<u64>,
}

// --- Matrix verification and recovery ----------------------------------------------------------

/// Whether this device is verified (cross-signed by the user).
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DeviceVerification {
    /// Not known yet, or the account has no cross-signing identity.
    Unknown,
    Verified,
    Unverified,
}

/// Whether the account's secrets and message keys are backed up behind a recovery key.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RecoveryStatus {
    Unknown,
    /// Set up, and this device has every secret.
    Enabled,
    /// Not set up.
    Disabled,
    /// Set up, but this device is missing secrets: enter the recovery key.
    Incomplete,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SecurityState {
    pub verification: DeviceVerification,
    pub recovery: RecoveryStatus,
    /// Another verified session exists that could verify this one.
    pub can_verify_with_other_device: bool,
}

/// One of the seven emojis to compare.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct VerificationEmoji {
    pub symbol: String,
    /// English name of the emoji.
    pub description: String,
}

/// Where an emoji verification with another session is.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum VerificationPhase {
    /// Waiting for the other session.
    Waiting,
    /// The other session asks to verify this one; accept to continue.
    Incoming,
    /// Check these are the same, in the same order, on the other session.
    CompareEmojis {
        emojis: Vec<VerificationEmoji>,
    },
    /// Confirmed here; waiting for the other session to confirm.
    Confirmed,
    Done,
    Cancelled {
        reason: String,
    },
}

// --- Listeners (implemented in Kotlin) ---------------------------------------------------------
// All are called on core runtime threads: implementations must return quickly and never block.

#[uniffi::export(foreign)]
pub trait AccountsListener: Send + Sync {
    /// All accounts, in the order they were added.
    fn on_accounts(&self, accounts: Vec<Account>);
}

/// Receives the chats of an inbox subscription whenever they change.
#[uniffi::export(foreign)]
pub trait InboxListener: Send + Sync {
    fn on_inbox(&self, page: InboxPage);
}

/// Receives all spaces of all accounts on every change.
#[uniffi::export(foreign)]
pub trait SpaceListListener: Send + Sync {
    fn on_spaces(&self, spaces: Vec<SpaceSummary>);
}

#[uniffi::export(foreign)]
pub trait SpaceChildrenListener: Send + Sync {
    fn on_children(&self, children: SpaceChildren);
}

#[uniffi::export(foreign)]
pub trait SecurityListener: Send + Sync {
    fn on_state(&self, state: SecurityState);
}

#[uniffi::export(foreign)]
pub trait VerificationListener: Send + Sync {
    fn on_phase(&self, phase: VerificationPhase);
}

/// What the homeserver needs before a Matrix identity reset goes through.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum IdentityResetAuth {
    /// Nothing more: the reset is done.
    Done,
    /// The account password.
    Password,
    /// Approval in the browser at `url` (Matrix Authentication Service), then confirm.
    Approve { url: String },
}

/// A message from someone else that just arrived and should be notified (the network's mute
/// and mention settings already applied). History is never reported.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct IncomingMessage {
    pub chat: ChatRef,
    pub chat_name: String,
    pub is_direct: bool,
    pub event_id: String,
    pub sender_id: String,
    pub sender_name: Option<String>,
    pub body: MessageBody,
    pub timestamp_ms: u64,
    /// Mentions the user (or matches a keyword).
    pub is_mention: bool,
}

/// Told about every [`IncomingMessage`] of every account.
#[uniffi::export(foreign)]
pub trait IncomingMessageListener: Send + Sync {
    fn on_message(&self, message: IncomingMessage);
}

/// Told when another session of a Matrix account asks to verify this device.
#[uniffi::export(foreign)]
pub trait IncomingVerificationListener: Send + Sync {
    fn on_request(
        &self,
        account_id: String,
        verification: std::sync::Arc<crate::api::MatrixVerification>,
    );
}

#[uniffi::export(foreign)]
pub trait WhatsAppLinkListener: Send + Sync {
    fn on_event(&self, event: WhatsAppLinkEvent);
}

#[uniffi::export(foreign)]
pub trait TimelineListener: Send + Sync {
    fn on_diffs(&self, diffs: Vec<TimelineDiff>);
}
