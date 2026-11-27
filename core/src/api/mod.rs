//! The UniFFI surface. Everything Kotlin can call or receive is declared in this module.
//!
//! Conventions, so later milestones stay consistent:
//! - One long-lived [`EstuaryCore`] object per process; Kotlin creates it once.
//! - Request/response calls are `async fn`s that do their work through [`runtime::run`].
//! - Streams of state are push-based: Kotlin passes a listener (a `#[uniffi::export(foreign)]`
//!   trait) and gets back a [`TaskHandle`] that stops the stream. Kotlin adapts this into a `Flow`.
//! - Only the unified types in [`types`] cross the boundary, never backend types.

mod matrix_login;
mod task;
mod timeline;
pub mod types;

use std::{
    path::PathBuf,
    sync::Arc,
    thread,
    time::{Duration, Instant},
};

use futures_util::StreamExt;
use tokio::{sync::OnceCell, time::MissedTickBehavior};

use self::types::{
    Accounts, AccountsListener, ChatListListener, ChatRef, ChatSummary, NetworkKind,
};
pub use self::{matrix_login::MatrixLogin, task::TaskHandle, timeline::ChatTimeline};
use crate::{
    error::CoreError,
    logging,
    networks::{
        Network,
        matrix::{MatrixContext, MatrixSlot, login},
    },
    runtime,
    secrets::StoreKeys,
};

/// Everything the core needs from the app at startup.
#[derive(Clone, uniffi::Record)]
pub struct CoreConfig {
    /// Private, non-backed-up directory for all of the core's state.
    pub data_dir: String,
    /// At least 32 random bytes from platform-protected storage; encrypts all local stores.
    pub store_key: Vec<u8>,
    /// Shown in the account's session list on other devices, e.g. "Estuary on Pixel 9".
    pub device_display_name: String,
    /// HTTP User-Agent, e.g. "Estuary/1.0 (Android 17; Pixel 9)".
    pub user_agent: String,
    pub oauth: OAuthClientConfig,
}

/// How Estuary registers itself with OAuth 2.0 authorization servers (MAS).
///
/// MAS requires the redirect URI's custom scheme to be the reverse-DNS of `client_uri`'s host,
/// e.g. `https://estuary.example.com` → `com.example.estuary:/oauth/callback`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct OAuthClientConfig {
    pub client_name: String,
    pub client_uri: String,
    pub redirect_uri: String,
    pub policy_uri: Option<String>,
    pub tos_uri: Option<String>,
    pub logo_uri: Option<String>,
}

/// Entry point to the Rust core. Kotlin creates exactly one per process.
#[derive(uniffi::Object)]
pub struct EstuaryCore {
    shared: Arc<Shared>,
    started_at: Instant,
}

struct Shared {
    data_dir: PathBuf,
    user_agent: String,
    matrix: Arc<MatrixSlot>,
    started: OnceCell<()>,
}

impl Shared {
    fn networks(&self) -> Vec<Arc<dyn Network>> {
        self.matrix
            .current()
            .into_iter()
            .map(|network| network as Arc<dyn Network>)
            .collect()
    }

    fn network(&self, kind: NetworkKind) -> Result<Arc<dyn Network>, CoreError> {
        self.networks()
            .into_iter()
            .find(|network| network.kind() == kind)
            .ok_or_else(|| CoreError::not_signed_in(format!("no {kind:?} account")))
    }
}

#[uniffi::export]
impl EstuaryCore {
    /// Creates the core: validates the configuration, creates the data directory and starts the
    /// shared runtime. Does blocking file I/O, so call it off the main thread. Then call
    /// [`Self::start`].
    #[uniffi::constructor]
    pub fn new(config: CoreConfig) -> Result<Arc<Self>, CoreError> {
        logging::init();
        if config.data_dir.trim().is_empty() {
            return Err(CoreError::invalid_argument("data_dir must not be empty"));
        }
        let data_dir = PathBuf::from(&config.data_dir);
        std::fs::create_dir_all(&data_dir).map_err(|e| {
            CoreError::storage(format!("cannot create {}: {e}", data_dir.display()))
        })?;
        let keys = Arc::new(StoreKeys::derive(&config.store_key)?);

        // Start the runtime now rather than lazily, so a failure surfaces at startup.
        runtime::handle();

        let matrix = MatrixSlot::new(MatrixContext {
            dir: data_dir.join("matrix"),
            keys,
            device_display_name: config.device_display_name,
            user_agent: config.user_agent.clone(),
            oauth: config.oauth,
        });
        Ok(Arc::new(Self {
            shared: Arc::new(Shared {
                data_dir,
                user_agent: config.user_agent,
                matrix,
                started: OnceCell::new(),
            }),
            started_at: Instant::now(),
        }))
    }

    /// Restores saved accounts and starts syncing them. Later calls return immediately.
    pub async fn start(&self) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .started
                .get_or_try_init(|| shared.matrix.restore())
                .await
                .map(|_| ())
        })
        .await
    }

    /// Streams the signed-in accounts and their connection state. Emits the current value first.
    pub fn subscribe_accounts(&self, listener: Arc<dyn AccountsListener>) -> Arc<TaskHandle> {
        let matrix = self.shared.matrix.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut accounts = matrix.subscribe();
            loop {
                let current = accounts.borrow_and_update().clone();
                let Some(network) = current else {
                    listener.on_accounts(Accounts { matrix: None });
                    if accounts.changed().await.is_err() {
                        return;
                    }
                    continue;
                };
                let mut connection = network.connection();
                loop {
                    connection.borrow_and_update();
                    listener.on_accounts(Accounts {
                        matrix: Some(network.account()),
                    });
                    tokio::select! {
                        changed = accounts.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        changed = connection.changed() => {
                            if changed.is_err() {
                                // The network is shutting down; wait for the slot to change.
                                if accounts.changed().await.is_err() { return; }
                                break;
                            }
                        }
                    }
                }
            }
        }))
    }

    /// Streams the unified chat list across all signed-in networks, most recently active first.
    pub fn subscribe_chats(&self, listener: Arc<dyn ChatListListener>) -> Arc<TaskHandle> {
        let shared = self.shared.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut accounts = shared.matrix.subscribe();
            loop {
                accounts.borrow_and_update();
                let networks = shared.networks();
                let mut latest = vec![Vec::new(); networks.len()];
                let mut updates = futures_util::stream::select_all(
                    networks
                        .iter()
                        .enumerate()
                        .map(|(i, network)| network.chats().map(move |chats| (i, chats))),
                );
                if networks.is_empty() {
                    listener.on_chats(Vec::new());
                }
                loop {
                    tokio::select! {
                        changed = accounts.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        Some((i, chats)) = updates.next() => {
                            latest[i] = chats;
                            listener.on_chats(merge_chat_lists(&latest));
                        }
                    }
                }
            }
        }))
    }

    /// Opens a chat's timeline.
    pub async fn open_timeline(&self, chat: ChatRef) -> Result<Arc<ChatTimeline>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.network(chat.network)?;
            Ok(ChatTimeline::new(network.open_timeline(&chat.id).await?))
        })
        .await
    }

    /// Opens the existing chat with, or starts a new one for, `address` on `network`.
    /// Matrix accepts `@user:server` (or just `user` on your own server), `#alias:server`,
    /// `!roomid:server`, and matrix.to / matrix: links. Returns the chat to navigate to.
    pub async fn start_chat(
        &self,
        network: NetworkKind,
        address: String,
    ) -> Result<ChatSummary, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move { shared.network(network)?.start_chat(&address).await }).await
    }

    /// Step 1 of signing in to Matrix: resolve `server` (a server name like `matrix.org` or a
    /// URL) and check it supports native sliding sync and a usable sign-in method.
    pub async fn matrix_begin_login(&self, server: String) -> Result<Arc<MatrixLogin>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let details = login::discover(&server, &shared.user_agent).await?;
            Ok(MatrixLogin::new(shared.matrix.clone(), details))
        })
        .await
    }

    /// Signs out of Matrix (also on the server, best effort) and deletes the account's local data.
    pub async fn matrix_logout(&self) -> Result<(), CoreError> {
        let matrix = self.shared.matrix.clone();
        runtime::run(async move { matrix.logout().await }).await
    }

    // --- Diagnostics --------------------------------------------------------------------------

    /// Static facts about the loaded native library.
    pub fn info(&self) -> CoreInfo {
        CoreInfo {
            version: env!("CARGO_PKG_VERSION").to_owned(),
            arch: std::env::consts::ARCH.to_owned(),
            build_profile: if cfg!(debug_assertions) {
                "debug"
            } else {
                "release"
            }
            .to_owned(),
            runtime_worker_threads: u32::try_from(runtime::worker_threads()).unwrap_or(u32::MAX),
            data_dir: self.shared.data_dir.display().to_string(),
        }
    }

    /// Async round trip through the shared runtime: sleeps `delay_ms` on a Tokio timer, then
    /// reports which thread did the work.
    pub async fn ping(&self, delay_ms: u32) -> Result<Pong, CoreError> {
        let delay = Duration::from_millis(delay_ms.into());
        runtime::run(async move {
            let start = Instant::now();
            tokio::time::sleep(delay).await;
            Ok(Pong {
                thread_name: thread::current().name().unwrap_or("<unnamed>").to_owned(),
                slept_ms: millis(start.elapsed()),
            })
        })
        .await
    }

    /// Calls `listener` every `interval_ms` until the returned handle is cancelled.
    pub fn subscribe_heartbeat(
        &self,
        interval_ms: u32,
        listener: Arc<dyn HeartbeatListener>,
    ) -> Result<Arc<TaskHandle>, CoreError> {
        if interval_ms == 0 {
            return Err(CoreError::invalid_argument(
                "interval_ms must be greater than zero",
            ));
        }
        let period = Duration::from_millis(interval_ms.into());
        let started_at = self.started_at;
        Ok(TaskHandle::new(runtime::handle().spawn(async move {
            let mut ticker = tokio::time::interval(period);
            ticker.set_missed_tick_behavior(MissedTickBehavior::Delay);
            let mut sequence = 0u64;
            loop {
                ticker.tick().await;
                listener.on_heartbeat(Heartbeat {
                    sequence,
                    uptime_ms: millis(started_at.elapsed()),
                });
                sequence = sequence.wrapping_add(1);
            }
        })))
    }
}

/// Merges per-network chat lists, most recently active first. A single list keeps the order its
/// network chose (Matrix also floats chats with unsent messages to the top).
fn merge_chat_lists(lists: &[Vec<ChatSummary>]) -> Vec<ChatSummary> {
    let mut non_empty = lists.iter().filter(|list| !list.is_empty());
    match (non_empty.next(), non_empty.next()) {
        (None, _) => Vec::new(),
        (Some(only), None) => only.clone(),
        _ => {
            let mut merged: Vec<ChatSummary> = lists.iter().flatten().cloned().collect();
            merged.sort_by_key(|chat| std::cmp::Reverse(chat.last_activity_ms));
            merged
        }
    }
}

fn millis(duration: Duration) -> u64 {
    u64::try_from(duration.as_millis()).unwrap_or(u64::MAX)
}

/// Static facts about the loaded native library.
#[derive(Debug, Clone, uniffi::Record)]
pub struct CoreInfo {
    /// Version of the `estuary-core` crate.
    pub version: String,
    /// CPU architecture the library was compiled for, e.g. `aarch64`.
    pub arch: String,
    /// `debug` or `release`.
    pub build_profile: String,
    /// Number of worker threads in the shared Tokio runtime.
    pub runtime_worker_threads: u32,
    /// Directory where the core keeps its state.
    pub data_dir: String,
}

/// Result of [`EstuaryCore::ping`].
#[derive(Debug, Clone, uniffi::Record)]
pub struct Pong {
    /// Name of the thread that ran the request; proves it ran on the shared runtime.
    pub thread_name: String,
    /// How long the request slept on a Tokio timer, as measured inside Rust.
    pub slept_ms: u64,
}

/// One tick of the diagnostic heartbeat stream.
#[derive(Debug, Clone, uniffi::Record)]
pub struct Heartbeat {
    /// 0 for the first heartbeat of a subscription, then increasing by one.
    pub sequence: u64,
    /// Milliseconds since the [`EstuaryCore`] was created.
    pub uptime_ms: u64,
}

/// Receives heartbeats. Implemented in Kotlin; called on a core thread, so return quickly.
#[uniffi::export(foreign)]
pub trait HeartbeatListener: Send + Sync {
    fn on_heartbeat(&self, heartbeat: Heartbeat);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::types::{ChatRef, NetworkKind};

    fn chat(id: &str, last_activity_ms: Option<u64>) -> ChatSummary {
        ChatSummary {
            chat: ChatRef {
                network: NetworkKind::Matrix,
                id: id.to_owned(),
            },
            name: id.to_owned(),
            avatar_url: None,
            is_direct: false,
            last_activity_ms,
            unread_count: 0,
            mention_count: 0,
            is_marked_unread: false,
            preview: None,
        }
    }

    #[test]
    fn single_list_keeps_network_order() {
        let list = vec![chat("a", Some(1)), chat("b", Some(5))];
        assert_eq!(merge_chat_lists(&[list.clone(), vec![]]), list);
    }

    #[test]
    fn multiple_lists_merge_by_recency_unknown_last() {
        let merged = merge_chat_lists(&[
            vec![chat("a", Some(3)), chat("b", None)],
            vec![chat("c", Some(7))],
        ]);
        let ids: Vec<_> = merged.iter().map(|c| c.chat.id.as_str()).collect();
        assert_eq!(ids, ["c", "a", "b"]);
    }

    fn test_config(name: &str) -> CoreConfig {
        CoreConfig {
            data_dir: std::env::temp_dir()
                .join(format!("estuary-core-{name}-{}", std::process::id()))
                .display()
                .to_string(),
            store_key: vec![9; 32],
            device_display_name: "test".into(),
            user_agent: "estuary-test".into(),
            oauth: OAuthClientConfig {
                client_name: "Estuary".into(),
                client_uri: "https://estuary.example.com".into(),
                redirect_uri: "com.example.estuary:/oauth/callback".into(),
                policy_uri: None,
                tos_uri: None,
                logo_uri: None,
            },
        }
    }

    #[test]
    fn new_rejects_empty_data_dir_and_short_key() {
        let mut config = test_config("bad");
        config.data_dir = " ".into();
        assert!(matches!(
            EstuaryCore::new(config),
            Err(CoreError::InvalidArgument { .. })
        ));
        let mut config = test_config("bad-key");
        config.store_key = vec![1; 8];
        assert!(matches!(
            EstuaryCore::new(config),
            Err(CoreError::InvalidArgument { .. })
        ));
    }

    #[tokio::test]
    async fn starts_signed_out_and_ping_uses_core_runtime() {
        let core = EstuaryCore::new(test_config("start")).unwrap();
        core.start().await.unwrap();
        assert!(core.shared.matrix.current().is_none());
        let pong = core.ping(1).await.unwrap();
        assert_eq!(pong.thread_name, runtime::THREAD_NAME);
    }
}
