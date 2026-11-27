//! Errors that cross the FFI boundary.

/// Every fallible core call returns this. In Kotlin it becomes the sealed exception class
/// `CoreException`, with one subclass per variant.
///
/// Variants carry plain strings rather than source errors because the source types (I/O errors,
/// SDK errors, …) cannot cross the FFI. Add context when converting, so the message is useful.
///
/// `export(Display)` makes the Kotlin exception's `toString()` use the `#[error]` text below.
#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi::export(Display)]
pub enum CoreError {
    /// The caller passed an argument the core cannot work with.
    #[error("invalid argument: {reason}")]
    InvalidArgument { reason: String },

    /// Reading or writing the core's on-disk state failed.
    #[error("storage error: {reason}")]
    Storage { reason: String },

    /// A background task panicked or was cancelled before it produced a result.
    #[error("background task failed: {reason}")]
    Task { reason: String },

    /// The server could not be reached or returned an unexpected error.
    #[error("network error: {reason}")]
    Network { reason: String },

    /// Credentials were rejected, the sign-in flow failed, or the session was revoked.
    #[error("authentication failed: {reason}")]
    Authentication { reason: String },

    /// The server lacks something Estuary requires (e.g. native sliding sync).
    #[error("unsupported: {reason}")]
    Unsupported { reason: String },

    /// The requested chat or object does not exist (any more).
    #[error("not found: {reason}")]
    NotFound { reason: String },

    /// The operation needs a signed-in account on that network.
    #[error("not signed in: {reason}")]
    NotSignedIn { reason: String },
}

impl CoreError {
    pub(crate) fn invalid_argument(reason: impl Into<String>) -> Self {
        Self::InvalidArgument {
            reason: reason.into(),
        }
    }

    pub(crate) fn storage(reason: impl Into<String>) -> Self {
        Self::Storage {
            reason: reason.into(),
        }
    }

    pub(crate) fn network(reason: impl Into<String>) -> Self {
        Self::Network {
            reason: reason.into(),
        }
    }

    pub(crate) fn authentication(reason: impl Into<String>) -> Self {
        Self::Authentication {
            reason: reason.into(),
        }
    }

    pub(crate) fn unsupported(reason: impl Into<String>) -> Self {
        Self::Unsupported {
            reason: reason.into(),
        }
    }

    pub(crate) fn not_found(reason: impl Into<String>) -> Self {
        Self::NotFound {
            reason: reason.into(),
        }
    }

    pub(crate) fn not_signed_in(reason: impl Into<String>) -> Self {
        Self::NotSignedIn {
            reason: reason.into(),
        }
    }
}
