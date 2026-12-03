//! Types of the Matrix account features (verifying people, sessions, QR sign-in, notification
//! settings, keys files, leaving a space) that the Matrix backend produces. The API itself is
//! in estuary-core's `api/matrix_account.rs`.

use super::types::{Account, ChatRef};

/// How far the user trusts another person's cryptographic identity.
#[derive(Debug, Clone, Copy, PartialEq, Eq, estuary_ffi::Enum)]
pub enum UserTrust {
    /// The user's own account (verify sessions from the security screen instead).
    Yourself,
    /// They have no cross-signing identity yet, so they can't be verified.
    NoIdentity,
    NotVerified,
    Verified,
    /// Their identity changed since it was first seen, without a verification.
    IdentityChanged,
    /// They were verified, then their identity changed: verify them again.
    VerificationBroken,
}

/// One session (device) of the account.
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
pub struct MatrixSessionInfo {
    pub device_id: String,
    pub name: Option<String>,
    /// Where and when the server last saw it, if it says.
    pub last_seen_ip: Option<String>,
    pub last_seen_ms: Option<u64>,
    /// This session.
    pub is_current: bool,
    /// Signed by the user's identity; `None` when it published no encryption keys.
    pub verified: Option<bool>,
}

/// The account's sessions, from [`EstuaryCore::matrix_sessions`].
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
pub struct MatrixSessionList {
    /// This session first, then the most recently active.
    pub sessions: Vec<MatrixSessionInfo>,
    /// Signed in with OAuth (MAS): sessions are signed out on the server's account page
    /// ([`EstuaryCore::matrix_session_end_url`]) rather than with the password.
    pub uses_oauth: bool,
    /// OAuth: the account page listing every session, if the server has one.
    pub manage_url: Option<String>,
}

/// Where signing in with a QR code is.
#[derive(Debug, Clone, PartialEq, estuary_ffi::Enum)]
pub enum MatrixQrLoginProgress {
    /// Connecting to the other session.
    Connecting,
    /// Connected: the user types this code into the other session, which checks it.
    CheckCode { code: String },
    /// The other session approves the sign-in; it may show this code.
    WaitingForApproval { user_code: String },
    /// Signed in; receiving the account's keys from the other session.
    SyncingKeys,
    /// Done: the account has been added.
    Done { account: Account },
    /// Signing in stopped. Scan a new code to try again.
    Failed { message: String },
}

/// A chat's default notifications, as push rules can express them.
#[derive(Debug, Clone, Copy, PartialEq, Eq, estuary_ffi::Enum)]
pub enum DefaultNotificationMode {
    AllMessages,
    /// Only messages that mention the user or contain a keyword.
    MentionsAndKeywords,
}

/// The account's notification settings, shared by all of the user's Matrix apps.
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
pub struct MatrixNotificationSettings {
    /// Off: nothing on this account notifies (in any of the user's Matrix apps).
    pub enabled: bool,
    /// Defaults for one-to-one and group chats; `None` when encrypted and unencrypted chats
    /// differ (setting one sets both).
    pub one_to_one: Option<DefaultNotificationMode>,
    pub group: Option<DefaultNotificationMode>,
    /// @room mentions notify.
    pub room_mentions: bool,
    /// Words that make a message notify.
    pub keywords: Vec<String>,
}

/// The outcome of importing message keys.
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
pub struct RoomKeyImport {
    /// Keys that were new to this device.
    pub imported: u64,
    /// Keys in the file.
    pub total: u64,
}

/// A room or sub-space inside a space the user is leaving, which can be left with it.
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
pub struct SpaceLeaveRoom {
    pub chat: ChatRef,
    pub name: String,
    pub avatar_url: Option<String>,
    pub is_space: bool,
    /// In no other space the user is in (suggested for leaving along).
    pub only_in_this_space: bool,
    /// The user is its last administrator: nobody could manage it after they leave.
    pub is_last_admin: bool,
}
