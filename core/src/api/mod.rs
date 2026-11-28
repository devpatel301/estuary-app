//! The UniFFI surface. Everything Kotlin can call or receive is declared in this module.
//!
//! Conventions, so later milestones stay consistent:
//! - One long-lived [`EstuaryCore`] object per process; Kotlin creates it once.
//! - Request/response calls are `async fn`s that do their work through [`runtime::run`].
//! - Streams of state are push-based: Kotlin passes a listener (a `#[uniffi::export(foreign)]`
//!   trait) and gets back a [`TaskHandle`] that stops the stream. Kotlin adapts this into a `Flow`.
//! - Only the unified types in [`types`] cross the boundary, never backend types.

mod matrix_login;
mod security;
mod space;
mod task;
mod timeline;
pub mod types;
mod whatsapp_link;

use std::{
    path::PathBuf,
    sync::Arc,
    thread,
    time::{Duration, Instant},
};

use futures_util::StreamExt;
use tokio::{sync::OnceCell, time::MissedTickBehavior};

use self::types::{
    Account, AccountsListener, ChatRef, ChatSummary, DirectoryPage, InboxListener, InboxQuery,
    MessageSearchPage, NewRoom, PersonResult, QrMatrix, SpaceListListener, WhatsAppLinkListener,
};
pub use self::{
    matrix_login::MatrixLogin,
    security::{IdentityReset, MatrixSecurity, MatrixVerification},
    space::SpaceView,
    task::TaskHandle,
    timeline::ChatTimeline,
    whatsapp_link::WhatsAppLink,
};
use crate::{
    accounts::{AccountRegistry, Backend},
    error::CoreError,
    inbox::Inbox,
    logging,
    networks::{
        matrix::{MatrixContext, login},
        whatsapp::WhatsAppContext,
    },
    runtime::{self, AbortOnDrop},
    secrets::StoreKeys,
    util::watch_stream,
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
    /// Where downloaded files and avatars are cached (the app's cache directory, which Android
    /// may clear). Defaults to `<data_dir>/cache`.
    #[uniffi(default = None)]
    pub cache_dir: Option<String>,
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
    cache_dir: PathBuf,
    user_agent: String,
    matrix: Arc<MatrixContext>,
    accounts: Arc<AccountRegistry>,
    inbox: Arc<Inbox>,
    /// Keeps the inbox index in step with the accounts, once they are restored.
    started: OnceCell<AbortOnDrop<()>>,
}

#[uniffi::export]
impl EstuaryCore {
    /// Creates the core: validates the configuration, creates the data directory and starts the
    /// shared runtime. Does blocking file I/O, so call it off the main thread. Then call
    /// [`Self::start`].
    #[uniffi::constructor]
    pub fn new(config: CoreConfig) -> Result<Arc<Self>, CoreError> {
        logging::init();
        // Both rustls crypto backends end up in the binary (matrix-sdk: aws-lc-rs; whatsapp-rust's
        // WebSocket transport: ring), so rustls can't pick a default by itself. Use aws-lc-rs.
        let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();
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

        let matrix = Arc::new(MatrixContext {
            keys,
            device_display_name: config.device_display_name,
            user_agent: config.user_agent.clone(),
            oauth: config.oauth,
        });
        let backends: Vec<Arc<dyn Backend>> = vec![matrix.clone(), Arc::new(WhatsAppContext)];
        let accounts = AccountRegistry::new(data_dir.join("accounts"), backends);
        let inbox = Inbox::open(data_dir.join("inbox.db"))?;
        Ok(Arc::new(Self {
            shared: Arc::new(Shared {
                cache_dir: config
                    .cache_dir
                    .as_deref()
                    .filter(|d| !d.trim().is_empty())
                    .map_or_else(|| data_dir.join("cache"), PathBuf::from),
                data_dir,
                user_agent: config.user_agent,
                matrix,
                accounts,
                inbox,
                started: OnceCell::new(),
            }),
            started_at: Instant::now(),
        }))
    }

    /// Restores saved accounts and starts syncing them. Later calls return immediately.
    ///
    /// The inbox ([`Self::subscribe_inbox`]) can be read before: it shows the chats stored at the
    /// last run until the accounts are back.
    pub async fn start(&self) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .started
                .get_or_try_init(|| async {
                    // Milestone 2 kept its single Matrix account in `<data_dir>/matrix`.
                    shared
                        .matrix
                        .migrate_legacy(&shared.data_dir.join("matrix"), &shared.accounts)
                        .await;
                    shared.accounts.restore().await?;
                    runtime::handle().spawn(prune_cache(shared.cache_dir.clone()));
                    Ok::<_, CoreError>(shared.inbox.mirror(shared.accounts.subscribe()))
                })
                .await
                .map(|_| ())
        })
        .await
    }

    /// Streams all accounts and their connection state, in the order they were added. Emits the
    /// current list first, then again on every change.
    pub fn subscribe_accounts(&self, listener: Arc<dyn AccountsListener>) -> Arc<TaskHandle> {
        let registry = self.shared.accounts.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut list = registry.subscribe();
            let mut last: Option<Vec<Account>> = None;
            loop {
                let networks = list.borrow_and_update().clone();
                let mut current: Vec<Account> = networks
                    .iter()
                    .map(|network| network.account().borrow().clone())
                    .collect();
                let mut updates = futures_util::stream::select_all(
                    networks.iter().enumerate().map(|(i, network)| {
                        watch_stream(network.account()).map(move |account| (i, account))
                    }),
                );
                loop {
                    if last.as_ref() != Some(&current) {
                        listener.on_accounts(current.clone());
                        last = Some(current.clone());
                    }
                    tokio::select! {
                        changed = list.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        Some((i, account)) = updates.next() => current[i] = account,
                    }
                }
            }
        }))
    }

    /// Streams the first `limit` chats of the unified inbox that match `query`: invitations
    /// first, then the most recently active. Emits now and whenever they change. To show more,
    /// subscribe again with a higher limit.
    pub fn subscribe_inbox(
        &self,
        query: InboxQuery,
        limit: u32,
        listener: Arc<dyn InboxListener>,
    ) -> Arc<TaskHandle> {
        TaskHandle::new(self.shared.inbox.subscribe(query, limit, listener))
    }

    /// Streams the spaces of all accounts (top-level ones first, by name).
    pub fn subscribe_spaces(&self, listener: Arc<dyn SpaceListListener>) -> Arc<TaskHandle> {
        TaskHandle::new(self.shared.inbox.subscribe_spaces(listener))
    }

    /// Searches the messages of all accounts for `text`: every word, as the start of a word,
    /// ignoring case and accents. Newest first, `limit` per page; pass the page's
    /// `next_before_ms` as `before_ms` for the next one.
    pub async fn search_messages(
        &self,
        text: String,
        before_ms: Option<u64>,
        limit: u32,
    ) -> Result<MessageSearchPage, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let networks = shared.accounts.list();
            shared
                .inbox
                .search_messages(networks, &text, before_ms, limit)
                .await
        })
        .await
    }

    /// Opens a chat's timeline.
    pub async fn open_timeline(&self, chat: ChatRef) -> Result<Arc<ChatTimeline>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            Ok(ChatTimeline::new(network.open_timeline(&chat.id).await?))
        })
        .await
    }

    /// Opens the existing chat with, or starts a new one for, `address` from the account
    /// `account_id`. Matrix accepts `@user:server` (or just `user` on your own server),
    /// `#alias:server`, `!roomid:server`, and matrix.to / matrix: links. Returns the chat to
    /// navigate to.
    pub async fn start_chat(
        &self,
        account_id: String,
        address: String,
    ) -> Result<ChatSummary, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move { shared.accounts.get(&account_id)?.start_chat(&address).await })
            .await
    }

    /// Accepts (joins) or declines an invitation. The chat list updates by itself.
    pub async fn respond_to_invite(&self, chat: ChatRef, accept: bool) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .accounts
                .get(&chat.account_id)?
                .respond_to_invite(&chat.id, accept)
                .await
        })
        .await
    }

    /// Marks a chat as a favourite (Matrix: favourite tag; WhatsApp: pinned) or not.
    pub async fn set_favourite(&self, chat: ChatRef, favourite: bool) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .accounts
                .get(&chat.account_id)?
                .set_favourite(&chat.id, favourite)
                .await
        })
        .await
    }

    /// Marks a chat as low priority (Matrix: low-priority tag; WhatsApp: archived) or not.
    pub async fn set_low_priority(&self, chat: ChatRef, low: bool) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .accounts
                .get(&chat.account_id)?
                .set_low_priority(&chat.id, low)
                .await
        })
        .await
    }

    /// Browses a space's rooms and sub-spaces (Matrix) or a community's groups (WhatsApp),
    /// including ones the user hasn't joined.
    pub async fn open_space(&self, space: ChatRef) -> Result<Arc<SpaceView>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let view = shared
                .accounts
                .get(&space.account_id)?
                .open_space(&space.id)
                .await?;
            Ok(SpaceView::new(view))
        })
        .await
    }

    /// People to start a chat with, from every account: Matrix user directories and WhatsApp
    /// contacts whose name or address matches `query`.
    pub async fn search_people(&self, query: String) -> Result<Vec<PersonResult>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let query = query.trim().to_owned();
            if query.is_empty() {
                return Ok(Vec::new());
            }
            let networks = shared.accounts.list();
            let results = futures_util::future::join_all(
                networks.iter().map(|network| network.search_people(&query)),
            )
            .await;
            let mut people = Vec::new();
            for result in results {
                match result {
                    Ok(found) => people.extend(found),
                    Err(e) => tracing::warn!("people search failed: {e}"),
                }
            }
            Ok(people)
        })
        .await
    }

    /// Creates a room, space (Matrix), group or community (WhatsApp) on account `account_id`.
    pub async fn create_room(
        &self,
        account_id: String,
        room: NewRoom,
    ) -> Result<ChatSummary, CoreError> {
        if room.name.trim().is_empty() {
            return Err(CoreError::invalid_argument("give it a name"));
        }
        let shared = self.shared.clone();
        runtime::run(async move { shared.accounts.get(&account_id)?.create_room(room).await }).await
    }

    /// Searches the public room directory of `server` (default: the account's homeserver) for
    /// `term`. Pass the previous page's `next_batch` as `since` for more.
    pub async fn search_room_directory(
        &self,
        account_id: String,
        term: Option<String>,
        server: Option<String>,
        since: Option<String>,
    ) -> Result<DirectoryPage, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .accounts
                .get(&account_id)?
                .search_directory(term, server, since)
                .await
        })
        .await
    }

    /// Verification and recovery of a Matrix account's device.
    pub fn matrix_security(&self, account_id: String) -> Result<Arc<MatrixSecurity>, CoreError> {
        let network = self.shared.accounts.get(&account_id)?;
        let matrix = network
            .as_any()
            .downcast_ref::<crate::networks::matrix::MatrixNetwork>()
            .ok_or_else(|| CoreError::invalid_argument("not a Matrix account"))?;
        Ok(MatrixSecurity::new(matrix.client().clone()))
    }

    /// Tells `listener` whenever another session of a Matrix account asks to verify this
    /// device.
    pub fn subscribe_verification_requests(
        &self,
        listener: Arc<dyn types::IncomingVerificationListener>,
    ) -> Arc<TaskHandle> {
        let registry = self.shared.accounts.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut list = registry.subscribe();
            loop {
                let networks = list.borrow_and_update().clone();
                let mut requests =
                    futures_util::stream::select_all(networks.iter().filter_map(|n| {
                        let matrix = n
                            .as_any()
                            .downcast_ref::<crate::networks::matrix::MatrixNetwork>()?;
                        let id = n.id().to_string();
                        Some(
                            crate::util::broadcast_stream(matrix.verification_requests())
                                .map(move |request| (id.clone(), request))
                                .boxed(),
                        )
                    }));
                loop {
                    tokio::select! {
                        changed = list.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        Some((account, request)) = requests.next() => {
                            listener.on_request(account, MatrixVerification::new(request));
                        }
                    }
                }
            }
        }))
    }

    /// Downloads a message's file or thumbnail (`MediaInfo::source` / `thumbnail`) into the
    /// cache, or finds it there, and returns its path.
    pub async fn load_media(
        &self,
        account_id: String,
        source: String,
    ) -> Result<String, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let dir = shared.cache_dir.join("media").join(&account_id);
            let path = dir.join(cache_name(&source));
            if tokio::fs::try_exists(&path).await.unwrap_or(false) {
                return Ok(path.to_string_lossy().into_owned());
            }
            let bytes = shared
                .accounts
                .get(&account_id)?
                .load_media(&source)
                .await?;
            write_file(&dir, &path, &bytes).await?;
            Ok(path.to_string_lossy().into_owned())
        })
        .await
    }

    /// The path of a small avatar image for `avatar` (an `avatar_url`), fetched at most once a
    /// day; `None` if there is none.
    pub async fn load_avatar(
        &self,
        account_id: String,
        avatar: String,
    ) -> Result<Option<String>, CoreError> {
        const FRESH: Duration = Duration::from_secs(24 * 60 * 60);
        let shared = self.shared.clone();
        runtime::run(async move {
            let dir = shared.cache_dir.join("avatars").join(&account_id);
            let path = dir.join(cache_name(&avatar));
            let none = path.with_extension("none");
            let age = |p: &std::path::Path| {
                std::fs::metadata(p)
                    .and_then(|m| m.modified())
                    .ok()
                    .and_then(|t| t.elapsed().ok())
            };
            if age(&path).is_some_and(|a| a < FRESH) {
                return Ok(Some(path.to_string_lossy().into_owned()));
            }
            if age(&none).is_some_and(|a| a < FRESH) {
                return Ok(None);
            }
            match shared.accounts.get(&account_id)?.load_avatar(&avatar).await {
                Ok(Some(bytes)) => {
                    write_file(&dir, &path, &bytes).await?;
                    let _ = tokio::fs::remove_file(&none).await;
                    Ok(Some(path.to_string_lossy().into_owned()))
                }
                Ok(None) => {
                    write_file(&dir, &none, &[]).await?;
                    let _ = tokio::fs::remove_file(&path).await;
                    Ok(None)
                }
                // Offline or rate-limited: an older picture is better than none.
                Err(e) if age(&path).is_some() => {
                    tracing::debug!("avatar refresh failed: {e}");
                    Ok(Some(path.to_string_lossy().into_owned()))
                }
                Err(e) => Err(e),
            }
        })
        .await
    }

    /// Whether the chat is muted.
    pub async fn is_muted(&self, chat: ChatRef) -> Result<bool, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .accounts
                .get(&chat.account_id)?
                .is_muted(&chat.id)
                .await
        })
        .await
    }

    /// Mutes or unmutes the chat everywhere (Matrix: the account's notification rules;
    /// WhatsApp: synced to the phone).
    pub async fn set_muted(&self, chat: ChatRef, muted: bool) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            shared
                .accounts
                .get(&chat.account_id)?
                .set_muted(&chat.id, muted)
                .await
        })
        .await
    }

    /// Tells `listener` about every new message to notify, from every account (also accounts
    /// added later).
    pub fn subscribe_incoming(
        &self,
        listener: Arc<dyn types::IncomingMessageListener>,
    ) -> Arc<TaskHandle> {
        let registry = self.shared.accounts.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut list = registry.subscribe();
            loop {
                let networks = list.borrow_and_update().clone();
                let mut messages =
                    futures_util::stream::select_all(networks.iter().map(|n| n.incoming()));
                loop {
                    tokio::select! {
                        changed = list.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        Some(message) = messages.next() => listener.on_message(message),
                    }
                }
            }
        }))
    }

    /// The device switched networks (or came back online): reconnect every account now.
    pub async fn reconnect(&self) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let networks = shared.accounts.list();
            futures_util::future::join_all(networks.iter().map(|n| n.reconnect())).await;
            Ok(())
        })
        .await
    }

    /// `text` as a QR code, e.g. to share an invite link. `None` if it is too long.
    pub fn qr_code(&self, text: String) -> Option<QrMatrix> {
        crate::util::qr_matrix(&text)
    }

    /// Step 1 of signing in to Matrix: resolve `server` (a server name like `matrix.org` or a
    /// URL) and check it supports native sliding sync and a usable sign-in method.
    pub async fn matrix_begin_login(&self, server: String) -> Result<Arc<MatrixLogin>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let details = login::discover(&server, &shared.user_agent).await?;
            Ok(MatrixLogin::new(
                shared.matrix.clone(),
                shared.accounts.clone(),
                details,
            ))
        })
        .await
    }

    /// Starts linking a WhatsApp account as a device of the user's phone. `listener` receives QR
    /// codes to show, then the outcome; on success the account is added (accounts listeners
    /// fire). Keep the returned object while linking; closing it cancels.
    pub async fn whatsapp_begin_link(
        &self,
        listener: Arc<dyn WhatsAppLinkListener>,
    ) -> Result<Arc<WhatsAppLink>, CoreError> {
        let registry = self.shared.accounts.clone();
        runtime::run(async move {
            let network = WhatsAppContext::begin_link(registry, listener).await?;
            Ok(WhatsAppLink::new(network))
        })
        .await
    }

    /// Links a WhatsApp account again after the phone unlinked it (its connection is
    /// `SignedOut`). Works like [`Self::whatsapp_begin_link`]; stored chats are kept, unless a
    /// different phone number is linked.
    pub async fn whatsapp_relink(
        &self,
        account_id: String,
        listener: Arc<dyn WhatsAppLinkListener>,
    ) -> Result<Arc<WhatsAppLink>, CoreError> {
        let registry = self.shared.accounts.clone();
        runtime::run(async move {
            let network = registry.get(&account_id)?;
            let network = WhatsAppContext::relink(&network, registry, listener).await?;
            Ok(WhatsAppLink::new(network))
        })
        .await
    }

    /// Signs out of an account (on the server too, best effort) and deletes its local data.
    pub async fn sign_out(&self, account_id: String) -> Result<(), CoreError> {
        let registry = self.shared.accounts.clone();
        runtime::run(async move { registry.remove(&account_id, true).await }).await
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

/// A file name for a cache key.
fn cache_name(key: &str) -> String {
    use sha2::{Digest, Sha256};
    Sha256::digest(key.as_bytes())
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

/// Writes `bytes` to `path` all at once (a partial file never appears under the final name).
async fn write_file(
    dir: &std::path::Path,
    path: &std::path::Path,
    bytes: &[u8],
) -> Result<(), CoreError> {
    let storage = |e: std::io::Error| CoreError::storage(format!("cannot write the cache: {e}"));
    tokio::fs::create_dir_all(dir).await.map_err(storage)?;
    let tmp = path.with_extension("part");
    tokio::fs::write(&tmp, bytes).await.map_err(storage)?;
    tokio::fs::rename(&tmp, path).await.map_err(storage)
}

/// Deletes cached files nobody opened for a month.
async fn prune_cache(dir: PathBuf) {
    const MAX_AGE: Duration = Duration::from_secs(30 * 24 * 60 * 60);
    let mut stack = vec![dir];
    while let Some(dir) = stack.pop() {
        let Ok(mut entries) = tokio::fs::read_dir(&dir).await else {
            continue;
        };
        while let Ok(Some(entry)) = entries.next_entry().await {
            let Ok(meta) = entry.metadata().await else {
                continue;
            };
            if meta.is_dir() {
                stack.push(entry.path());
            } else if meta
                .accessed()
                .or_else(|_| meta.modified())
                .ok()
                .and_then(|t| t.elapsed().ok())
                .is_some_and(|age| age > MAX_AGE)
            {
                let _ = tokio::fs::remove_file(entry.path()).await;
            }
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
            cache_dir: None,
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
        assert!(core.shared.accounts.list().is_empty());
        let pong = core.ping(1).await.unwrap();
        assert_eq!(pong.thread_name, runtime::THREAD_NAME);
    }
}
