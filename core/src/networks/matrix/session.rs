//! The saved Matrix session: tokens plus what is needed to rebuild the `Client` without any
//! network round trip. Stored sealed (encrypted + authenticated) with [`StoreKeys`], because
//! matrix-sdk keeps custom store values in plain text.

use std::path::{Path, PathBuf};

use matrix_sdk::{
    AuthSession, Client, authentication::matrix::MatrixSession,
    authentication::oauth::OAuthSession, sliding_sync::Version,
};
use serde::{Deserialize, Serialize};
use tracing::warn;

use crate::{error::CoreError, secrets::StoreKeys};

const SESSION_FILE: &str = "session.bin";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum SlidingSyncFlavor {
    /// MSC4186 as advertised under `org.matrix.simplified_msc3575`.
    Unstable,
    /// The stabilised endpoint.
    Stable,
}

impl SlidingSyncFlavor {
    pub(crate) fn from_version(version: &Version) -> Option<Self> {
        match version {
            Version::Stable => Some(Self::Stable),
            Version::Unstable => Some(Self::Unstable),
            Version::None => None,
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(tag = "type", content = "session", rename_all = "snake_case")]
pub(crate) enum SavedAuth {
    Password(MatrixSession),
    OAuth(OAuthSession),
}

#[derive(Serialize, Deserialize)]
pub(crate) struct SavedSession {
    pub(crate) homeserver_url: String,
    pub(crate) sliding_sync: SlidingSyncFlavor,
    /// Name of the store directory under `<data_dir>/matrix/`.
    pub(crate) store_dir: String,
    pub(crate) auth: SavedAuth,
}

impl SavedSession {
    /// Captures the current session of a signed-in client.
    pub(crate) fn capture(client: &Client, store_dir: &Path) -> Result<Self, CoreError> {
        let auth = match client.session() {
            Some(AuthSession::Matrix(session)) => SavedAuth::Password(session),
            Some(AuthSession::OAuth(session)) => SavedAuth::OAuth(*session),
            Some(_) => return Err(CoreError::unsupported("unknown Matrix authentication type")),
            None => return Err(CoreError::not_signed_in("the Matrix client has no session")),
        };
        let sliding_sync = SlidingSyncFlavor::from_version(&client.sliding_sync_version())
            .ok_or_else(|| CoreError::unsupported("no sliding sync version selected"))?;
        let store_dir = store_dir
            .file_name()
            .and_then(|n| n.to_str())
            .ok_or_else(|| CoreError::storage("store directory has no valid name"))?
            .to_owned();
        Ok(Self {
            homeserver_url: client.homeserver().to_string(),
            sliding_sync,
            store_dir,
            auth,
        })
    }
}

/// Location and key of the sealed session file.
pub(crate) struct SessionFile {
    path: PathBuf,
}

impl SessionFile {
    pub(crate) fn new(matrix_dir: &Path) -> Self {
        Self {
            path: matrix_dir.join(SESSION_FILE),
        }
    }

    pub(crate) async fn save(
        &self,
        keys: &StoreKeys,
        session: &SavedSession,
    ) -> Result<(), CoreError> {
        let json = zeroize::Zeroizing::new(
            serde_json::to_vec(session).map_err(|e| CoreError::storage(e.to_string()))?,
        );
        let sealed = keys.seal(&json)?;
        // Write-then-rename so a crash never leaves a half-written session behind.
        let tmp = self.path.with_extension("tmp");
        tokio::fs::write(&tmp, sealed)
            .await
            .map_err(|e| CoreError::storage(format!("cannot write session: {e}")))?;
        tokio::fs::rename(&tmp, &self.path)
            .await
            .map_err(|e| CoreError::storage(format!("cannot replace session: {e}")))
    }

    /// Returns `None` if there is no session, or if it cannot be read with this key (in which
    /// case it is unusable and gets deleted).
    pub(crate) async fn load(&self, keys: &StoreKeys) -> Option<SavedSession> {
        let sealed = match tokio::fs::read(&self.path).await {
            Ok(bytes) => bytes,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return None,
            Err(e) => {
                warn!("cannot read saved Matrix session: {e}");
                return None;
            }
        };
        let parsed = keys.open(&sealed).and_then(|json| {
            serde_json::from_slice(&json).map_err(|e| CoreError::storage(e.to_string()))
        });
        match parsed {
            Ok(session) => Some(session),
            Err(e) => {
                warn!("discarding unreadable Matrix session: {e}");
                self.delete().await;
                None
            }
        }
    }

    pub(crate) async fn delete(&self) {
        if let Err(e) = tokio::fs::remove_file(&self.path).await
            && e.kind() != std::io::ErrorKind::NotFound
        {
            warn!("cannot delete Matrix session file: {e}");
        }
    }
}
