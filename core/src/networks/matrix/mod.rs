//! Matrix backend: matrix-sdk + matrix-sdk-ui behind the [`Network`] trait.
//!
//! - [`MatrixSlot`] owns the (single) Matrix account: restore at startup, activation after login,
//!   logout, and revocation. All of those are serialised by one lock.
//! - [`MatrixNetwork`] is a live, signed-in account: the sync service plus background tasks that
//!   mirror the room list into [`ChatSummary`] rows and keep the session file up to date.

mod address;
mod convert;
pub(crate) mod login;
mod session;
mod timeline;

use std::{
    path::{Path, PathBuf},
    pin::pin,
    sync::{Arc, Weak},
    time::Duration,
};

use async_trait::async_trait;
use futures_util::{StreamExt, stream::BoxStream};
use matrix_sdk::{
    Client, ClientBuildError, ClientBuilder, Room, SessionChange, SqliteStoreConfig,
    encryption::{BackupDownloadStrategy, EncryptionSettings},
    ruma::{RoomId, TransactionId, api::error::ErrorKind},
    sliding_sync::VersionBuilder,
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    room_list_service::{RoomListItem, RoomListService, filters},
    sync_service::{self, SyncService},
    timeline::{LatestEventValue, RoomExt},
};
use tokio::sync::{Mutex, broadcast::error::RecvError, watch};
use tracing::{info, warn};

use self::{
    address::ChatAddress,
    session::{SavedAuth, SavedSession, SessionFile, SlidingSyncFlavor},
};
use super::{Network, NetworkTimeline};
use crate::{
    api::{
        OAuthClientConfig,
        types::{ChatPreview, ChatRef, ChatSummary, ConnectionState, MatrixAccount, NetworkKind},
    },
    error::CoreError,
    runtime::{self, AbortOnDrop},
    secrets::StoreKeys,
    util::watch_stream,
};

/// Upper bound on rooms mirrored into the chat list. The unified inbox index (milestone 4)
/// replaces this with a database-backed, paged list.
const ROOM_LIST_LIMIT: usize = 500;

/// Everything a Matrix client needs from the app, shared by login flows and live accounts.
pub(crate) struct MatrixContext {
    /// `<data_dir>/matrix`: holds the sealed session file and one store directory per account.
    pub(crate) dir: PathBuf,
    pub(crate) keys: Arc<StoreKeys>,
    pub(crate) device_display_name: String,
    pub(crate) user_agent: String,
    pub(crate) oauth: OAuthClientConfig,
}

impl MatrixContext {
    fn new_store_dir(&self) -> PathBuf {
        self.dir.join(TransactionId::new().as_str())
    }

    /// Builder for a client with persistent, encrypted storage in `store_dir`. Makes no network
    /// requests: the homeserver URL and sliding sync flavour are already known.
    fn client_builder(
        &self,
        homeserver_url: &str,
        sliding_sync: SlidingSyncFlavor,
        store_dir: &Path,
    ) -> ClientBuilder {
        let version = match sliding_sync {
            SlidingSyncFlavor::Stable => VersionBuilder::Stable,
            SlidingSyncFlavor::Unstable => VersionBuilder::Unstable,
        };
        Client::builder()
            .homeserver_url(homeserver_url)
            .sliding_sync_version_builder(version)
            .sqlite_store_with_config_and_cache_path(
                SqliteStoreConfig::new(store_dir).key(Some(self.keys.sqlite_key())),
                None::<&Path>,
            )
            .handle_refresh_tokens()
            // Cross-signing and key backup are left untouched until the verification and
            // recovery screens exist (milestone 7), so signing in never alters account security.
            .with_encryption_settings(EncryptionSettings {
                auto_enable_cross_signing: false,
                backup_download_strategy: BackupDownloadStrategy::AfterDecryptionFailure,
                auto_enable_backups: false,
            })
            .user_agent(&self.user_agent)
    }
}

pub(crate) fn map_build_error(error: ClientBuildError) -> CoreError {
    match &error {
        ClientBuildError::SlidingSyncVersion(_) => CoreError::unsupported(
            "this homeserver doesn't support native sliding sync (MSC4186), which Estuary needs",
        ),
        ClientBuildError::InvalidServerName | ClientBuildError::Url(_) => {
            CoreError::invalid_argument("not a valid server name or address")
        }
        ClientBuildError::SqliteStore(_) => CoreError::storage(error.to_string()),
        _ => CoreError::network(format!("cannot reach the homeserver: {error}")),
    }
}

/// Owner of the Matrix account. Single account for now.
pub(crate) struct MatrixSlot {
    ctx: Arc<MatrixContext>,
    current: watch::Sender<Option<Arc<MatrixNetwork>>>,
    /// Serialises restore / activate / logout / invalidate / persist.
    lock: Mutex<()>,
}

impl MatrixSlot {
    pub(crate) fn new(ctx: MatrixContext) -> Arc<Self> {
        Arc::new(Self {
            ctx: Arc::new(ctx),
            current: watch::channel(None).0,
            lock: Mutex::new(()),
        })
    }

    pub(crate) fn context(&self) -> &Arc<MatrixContext> {
        &self.ctx
    }

    pub(crate) fn current(&self) -> Option<Arc<MatrixNetwork>> {
        self.current.borrow().clone()
    }

    pub(crate) fn subscribe(&self) -> watch::Receiver<Option<Arc<MatrixNetwork>>> {
        self.current.subscribe()
    }

    fn session_file(&self) -> SessionFile {
        SessionFile::new(&self.ctx.dir)
    }

    /// Restores the saved session, if any, and starts syncing. A session that can no longer be
    /// opened (different key, corrupt store) is discarded: the user simply signs in again.
    pub(crate) async fn restore(self: &Arc<Self>) -> Result<(), CoreError> {
        let _guard = self.lock.lock().await;
        if self.current.borrow().is_some() {
            return Ok(());
        }
        tokio::fs::create_dir_all(&self.ctx.dir)
            .await
            .map_err(|e| CoreError::storage(format!("cannot create Matrix directory: {e}")))?;

        let Some(saved) = self.session_file().load(&self.ctx.keys).await else {
            self.remove_store_dirs_except(None).await;
            return Ok(());
        };
        let store_dir = self.ctx.dir.join(&saved.store_dir);

        match self.open_saved(&saved, &store_dir).await {
            Ok(client) => {
                self.remove_store_dirs_except(Some(&store_dir)).await;
                let network = MatrixNetwork::start(client, store_dir, Arc::downgrade(self)).await?;
                info!(user_id = %network.user_id(), "restored Matrix session");
                self.current.send_replace(Some(network));
            }
            Err(e) => {
                warn!("cannot restore Matrix session, signing out locally: {e}");
                self.session_file().delete().await;
                self.remove_store_dirs_except(None).await;
            }
        }
        Ok(())
    }

    async fn open_saved(
        &self,
        saved: &SavedSession,
        store_dir: &Path,
    ) -> Result<Client, CoreError> {
        let client = self
            .ctx
            .client_builder(&saved.homeserver_url, saved.sliding_sync, store_dir)
            .build()
            .await
            .map_err(map_build_error)?;
        let restored = match &saved.auth {
            SavedAuth::Password(session) => client.restore_session(session.clone()).await,
            SavedAuth::OAuth(session) => client.restore_session(session.clone()).await,
        };
        restored.map_err(|e| CoreError::authentication(e.to_string()))?;
        Ok(client)
    }

    /// Takes over a client that a login flow just signed in.
    pub(crate) async fn activate(
        self: &Arc<Self>,
        client: Client,
        store_dir: PathBuf,
    ) -> Result<MatrixAccount, CoreError> {
        let _guard = self.lock.lock().await;
        if let Some(previous) = self.current.send_replace(None) {
            previous.shutdown_and_wipe().await;
        }
        let saved = SavedSession::capture(&client, &store_dir)?;
        self.session_file().save(&self.ctx.keys, &saved).await?;
        let network = MatrixNetwork::start(client, store_dir, Arc::downgrade(self)).await?;
        info!(user_id = %network.user_id(), "signed in to Matrix");
        let account = network.account();
        self.current.send_replace(Some(network));
        Ok(account)
    }

    /// Signs out on the server (best effort) and deletes all local data of the account.
    pub(crate) async fn logout(self: &Arc<Self>) -> Result<(), CoreError> {
        let _guard = self.lock.lock().await;
        let Some(network) = self.current.send_replace(None) else {
            return Err(CoreError::not_signed_in("no Matrix account"));
        };
        network.logout_on_server().await;
        self.session_file().delete().await;
        network.shutdown_and_wipe().await;
        Ok(())
    }

    /// The server revoked the session: forget the account locally.
    async fn invalidate(self: &Arc<Self>, store_dir: &Path) {
        let _guard = self.lock.lock().await;
        if !self.is_current(store_dir) {
            return;
        }
        if let Some(network) = self.current.send_replace(None) {
            self.session_file().delete().await;
            network.shutdown_and_wipe().await;
        }
    }

    /// Re-saves the session after a token refresh, unless the account changed meanwhile.
    async fn persist(self: &Arc<Self>, client: &Client, store_dir: &Path) -> Result<(), CoreError> {
        let _guard = self.lock.lock().await;
        if !self.is_current(store_dir) {
            return Ok(());
        }
        let saved = SavedSession::capture(client, store_dir)?;
        self.session_file().save(&self.ctx.keys, &saved).await
    }

    fn is_current(&self, store_dir: &Path) -> bool {
        self.current
            .borrow()
            .as_ref()
            .is_some_and(|n| n.store_dir == store_dir)
    }

    /// Deletes leftover store directories (e.g. from interrupted sign-ins). Startup only.
    async fn remove_store_dirs_except(&self, keep: Option<&Path>) {
        let Ok(mut entries) = tokio::fs::read_dir(&self.ctx.dir).await else {
            return;
        };
        while let Ok(Some(entry)) = entries.next_entry().await {
            let path = entry.path();
            let is_dir = entry.file_type().await.is_ok_and(|t| t.is_dir());
            if is_dir && Some(path.as_path()) != keep {
                remove_dir(&path).await;
            }
        }
    }
}

async fn remove_dir(path: &Path) {
    if let Err(e) = tokio::fs::remove_dir_all(path).await
        && e.kind() != std::io::ErrorKind::NotFound
    {
        warn!("cannot delete {}: {e}", path.display());
    }
}

/// A signed-in, syncing Matrix account.
pub(crate) struct MatrixNetwork {
    client: Client,
    sync_service: Arc<SyncService>,
    store_dir: PathBuf,
    chats: watch::Receiver<Vec<ChatSummary>>,
    connection: watch::Receiver<ConnectionState>,
    _tasks: Vec<AbortOnDrop<()>>,
}

impl MatrixNetwork {
    async fn start(
        client: Client,
        store_dir: PathBuf,
        slot: Weak<MatrixSlot>,
    ) -> Result<Arc<Self>, CoreError> {
        let sync_service = SyncService::builder(client.clone())
            .with_offline_mode()
            .build()
            .await
            .map_err(|e| CoreError::network(format!("cannot set up sync: {e}")))?;
        let sync_service = Arc::new(sync_service);

        let (chats_tx, chats) = watch::channel(Vec::new());
        let (connection_tx, connection) = watch::channel(ConnectionState::Connecting);
        let tasks = vec![
            runtime::spawn_guarded(mirror_room_list(sync_service.room_list_service(), chats_tx)),
            runtime::spawn_guarded(supervise_sync(sync_service.clone(), connection_tx)),
            runtime::spawn_guarded(watch_session(client.clone(), store_dir.clone(), slot)),
        ];
        sync_service.start().await;

        Ok(Arc::new(Self {
            client,
            sync_service,
            store_dir,
            chats,
            connection,
            _tasks: tasks,
        }))
    }

    fn user_id(&self) -> String {
        self.client
            .user_id()
            .map(ToString::to_string)
            .unwrap_or_default()
    }

    pub(crate) fn account(&self) -> MatrixAccount {
        MatrixAccount {
            user_id: self.user_id(),
            device_id: self
                .client
                .device_id()
                .map(ToString::to_string)
                .unwrap_or_default(),
            homeserver_url: self.client.homeserver().to_string(),
            connection: self.connection.borrow().clone(),
        }
    }

    pub(crate) fn connection(&self) -> watch::Receiver<ConnectionState> {
        self.connection.clone()
    }

    async fn logout_on_server(&self) {
        self.sync_service.stop().await;
        if let Err(e) = self.client.logout().await {
            warn!("server-side Matrix logout failed (local data is deleted anyway): {e}");
        }
    }

    async fn shutdown_and_wipe(&self) {
        self.sync_service.stop().await;
        remove_dir(&self.store_dir).await;
    }
}

#[async_trait]
impl Network for MatrixNetwork {
    fn kind(&self) -> NetworkKind {
        NetworkKind::Matrix
    }

    fn chats(&self) -> BoxStream<'static, Vec<ChatSummary>> {
        watch_stream(self.chats.clone())
    }

    async fn open_timeline(&self, chat_id: &str) -> Result<Arc<dyn NetworkTimeline>, CoreError> {
        let room_id = RoomId::parse(chat_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad room id {chat_id}: {e}")))?;
        let room = self
            .client
            .get_room(&room_id)
            .ok_or_else(|| CoreError::not_found(format!("room {chat_id}")))?;
        let timeline = room
            .timeline()
            .await
            .map_err(|e| CoreError::network(format!("cannot open timeline: {e}")))?;
        Ok(Arc::new(timeline::MatrixTimeline::new(timeline)))
    }

    async fn start_chat(&self, address: &str) -> Result<ChatSummary, CoreError> {
        let own_user = self.client.user_id();
        let room = match address::parse(address, own_user.map(|u| u.server_name()))? {
            ChatAddress::User(user_id) => {
                if own_user == Some(&*user_id) {
                    return Err(CoreError::invalid_argument("that's your own account"));
                }
                match self.client.get_dm_room(&user_id) {
                    Some(room) => room,
                    None => {
                        // A 404 proves the user doesn't exist; other failures (e.g. servers that
                        // restrict profile lookups) don't, so go ahead and invite.
                        if let Err(e) = self.client.account().fetch_user_profile_of(&user_id).await
                            && matches!(e.client_api_error_kind(), Some(ErrorKind::NotFound))
                        {
                            return Err(CoreError::not_found(format!("{user_id} doesn't exist")));
                        }
                        self.client
                            .create_dm(&user_id)
                            .await
                            .map_err(|e| room_error("cannot start the chat", e))?
                    }
                }
            }
            ChatAddress::Room { id, via } => self
                .client
                .join_room_by_id_or_alias(&id, &via)
                .await
                .map_err(|e| room_error(&format!("cannot join {id}"), e))?,
        };
        // Compute the name now; a brand-new room has no cached name until the next sync.
        let _ = room.display_name().await;
        Ok(chat_summary(&room).await)
    }
}

fn room_error(action: &str, error: matrix_sdk::Error) -> CoreError {
    match error.client_api_error_kind() {
        Some(ErrorKind::NotFound) => CoreError::not_found(format!("{action}: not found")),
        Some(ErrorKind::Forbidden) => CoreError::authentication(format!("{action}: not allowed")),
        _ => CoreError::network(format!("{action}: {error}")),
    }
}

// --- Background tasks ---------------------------------------------------------------------------

/// Keeps `tx` equal to the room list (joined rooms, as sorted by the SDK) as chat summaries.
async fn mirror_room_list(service: Arc<RoomListService>, tx: watch::Sender<Vec<ChatSummary>>) {
    loop {
        if let Err(e) = mirror_room_list_once(&service, &tx).await {
            warn!("room list stopped: {e}");
        }
        tokio::time::sleep(Duration::from_secs(5)).await;
    }
}

async fn mirror_room_list_once(
    service: &RoomListService,
    tx: &watch::Sender<Vec<ChatSummary>>,
) -> Result<(), CoreError> {
    let list = service
        .all_rooms()
        .await
        .map_err(|e| CoreError::network(format!("room list unavailable: {e}")))?;
    let (entries, controller) = list.entries_with_dynamic_adapters(ROOM_LIST_LIMIT);
    // Invitations are not handled yet; show joined rooms only.
    controller.set_filter(Box::new(filters::new_filter_joined()));
    let mut entries = pin!(entries);

    // Rows mirror the SDK list index-for-index; only changed rooms are recomputed.
    let mut rows: Vec<ChatSummary> = Vec::new();
    while let Some(diffs) = entries.next().await {
        for diff in diffs {
            apply_room_diff(&mut rows, diff).await;
        }
        tx.send_replace(rows.clone());
    }
    Ok(())
}

async fn apply_room_diff(rows: &mut Vec<ChatSummary>, diff: VectorDiff<RoomListItem>) {
    match diff {
        VectorDiff::Append { values } => {
            for item in &values {
                rows.push(chat_summary(item).await);
            }
        }
        VectorDiff::Clear => rows.clear(),
        VectorDiff::PushFront { value } => rows.insert(0, chat_summary(&value).await),
        VectorDiff::PushBack { value } => rows.push(chat_summary(&value).await),
        VectorDiff::PopFront => {
            if !rows.is_empty() {
                rows.remove(0);
            }
        }
        VectorDiff::PopBack => {
            rows.pop();
        }
        VectorDiff::Insert { index, value } => {
            let summary = chat_summary(&value).await;
            rows.insert(index.min(rows.len()), summary);
        }
        VectorDiff::Set { index, value } => {
            let summary = chat_summary(&value).await;
            if let Some(row) = rows.get_mut(index) {
                *row = summary;
            }
        }
        VectorDiff::Remove { index } => {
            if index < rows.len() {
                rows.remove(index);
            }
        }
        VectorDiff::Truncate { length } => rows.truncate(length),
        VectorDiff::Reset { values } => {
            rows.clear();
            for item in &values {
                rows.push(chat_summary(item).await);
            }
        }
    }
}

fn count(n: u64) -> u32 {
    u32::try_from(n).unwrap_or(u32::MAX)
}

async fn chat_summary(room: &Room) -> ChatSummary {
    let name = room
        .cached_display_name()
        .map(|name| name.to_string())
        .unwrap_or_else(|| room.room_id().to_string());
    let (preview, last_activity_ms) = latest_preview(room).await;
    ChatSummary {
        chat: ChatRef {
            network: NetworkKind::Matrix,
            id: room.room_id().to_string(),
        },
        name,
        avatar_url: room.avatar_url().map(|url| url.to_string()),
        is_direct: room.is_direct().await.unwrap_or(false),
        last_activity_ms,
        unread_count: count(room.num_unread_messages()),
        mention_count: count(room.num_unread_mentions()),
        is_marked_unread: room.is_marked_unread(),
        preview,
    }
}

async fn latest_preview(room: &Room) -> (Option<ChatPreview>, Option<u64>) {
    match RoomExt::latest_event(room).await {
        LatestEventValue::Remote {
            timestamp,
            sender,
            is_own,
            profile,
            content,
            ..
        } => (
            Some(ChatPreview {
                sender_name: convert::display_name(&profile)
                    .or_else(|| Some(sender.localpart().to_owned())),
                is_own,
                content: convert::event_content(&content),
            }),
            Some(convert::millis(timestamp)),
        ),
        LatestEventValue::Local {
            timestamp,
            profile,
            content,
            ..
        } => (
            Some(ChatPreview {
                sender_name: convert::display_name(&profile),
                is_own: true,
                content: convert::event_content(&content),
            }),
            Some(convert::millis(timestamp)),
        ),
        LatestEventValue::RemoteInvite { timestamp, .. } => {
            (None, Some(convert::millis(timestamp)))
        }
        LatestEventValue::None => (None, None),
    }
}

/// Mirrors the sync service state into `tx` and restarts sync after errors, with backoff.
async fn supervise_sync(sync: Arc<SyncService>, tx: watch::Sender<ConnectionState>) {
    const MIN_BACKOFF: Duration = Duration::from_secs(2);
    const MAX_BACKOFF: Duration = Duration::from_secs(60);

    let mut states = sync.state();
    let mut backoff = MIN_BACKOFF;
    loop {
        let state = states.get();
        tx.send_replace(match &state {
            sync_service::State::Idle => ConnectionState::Connecting,
            sync_service::State::Running => ConnectionState::Connected,
            sync_service::State::Offline => ConnectionState::Offline,
            sync_service::State::Error(e) => ConnectionState::Error {
                message: e.to_string(),
            },
            sync_service::State::Terminated => ConnectionState::Error {
                message: "sync stopped".to_owned(),
            },
        });
        match state {
            sync_service::State::Error(_) | sync_service::State::Terminated => {
                tokio::time::sleep(backoff).await;
                backoff = (backoff * 2).min(MAX_BACKOFF);
                sync.start().await;
            }
            sync_service::State::Running => backoff = MIN_BACKOFF,
            _ => {}
        }
        if states.next().await.is_none() {
            return;
        }
    }
}

/// Persists refreshed tokens, and forgets the account if the server revokes the session.
async fn watch_session(client: Client, store_dir: PathBuf, slot: Weak<MatrixSlot>) {
    let mut changes = client.subscribe_to_session_changes();
    loop {
        match changes.recv().await {
            Ok(SessionChange::TokensRefreshed) | Err(RecvError::Lagged(_)) => {
                let Some(slot) = slot.upgrade() else { return };
                if let Err(e) = slot.persist(&client, &store_dir).await {
                    warn!("cannot save refreshed Matrix tokens: {e}");
                }
            }
            Ok(SessionChange::UnknownToken(data)) => {
                warn!(soft_logout = data.soft_logout, "Matrix session was revoked");
                if let Some(slot) = slot.upgrade() {
                    // Detached: invalidating drops this network, which aborts this very task.
                    runtime::handle().spawn(async move { slot.invalidate(&store_dir).await });
                }
                return;
            }
            Err(RecvError::Closed) => return,
        }
    }
}
