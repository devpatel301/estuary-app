//! Matrix backend: matrix-sdk + matrix-sdk-ui behind the [`Network`] trait.
//!
//! - [`MatrixContext`] holds what every Matrix client needs and restores saved accounts
//!   ([`Backend`]).
//! - [`MatrixNetwork`] is a live, signed-in account: the sync service plus background tasks that
//!   mirror the room list into [`ChatSummary`] rows and keep the session file up to date.
//!
//! Each account's directory holds the sealed `session.bin` and the SDK's encrypted store in
//! `store/`.

mod address;
mod convert;
pub(crate) mod login;
mod session;
mod timeline;

use std::{path::Path, pin::pin, sync::Arc, time::Duration};

use async_trait::async_trait;
use futures_util::{StreamExt, stream::BoxStream};
use matrix_sdk::{
    Client, ClientBuildError, ClientBuilder, Room, RoomState, SessionChange, SqliteStoreConfig,
    encryption::{BackupDownloadStrategy, EncryptionSettings},
    ruma::{RoomId, api::error::ErrorKind},
    sliding_sync::VersionBuilder,
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    room_list_service::{RoomListItem, RoomListService, filters},
    sync_service::{self, SyncService},
    timeline::{LatestEventValue, RoomExt},
};
use tokio::sync::{broadcast::error::RecvError, watch};
use tracing::{info, warn};

use self::{
    address::ChatAddress,
    session::{SavedAuth, SavedSession, SessionFile, SlidingSyncFlavor},
};
use super::{Network, NetworkTimeline};
use crate::{
    accounts::{AccountHandle, AccountRegistry, Backend, NewAccount, remove_dir},
    api::{
        OAuthClientConfig,
        types::{
            Account, AccountDetails, ChatInvite, ChatPreview, ChatRef, ChatSummary,
            ConnectionState, NetworkKind,
        },
    },
    error::CoreError,
    runtime::{self, AbortOnDrop},
    secrets::StoreKeys,
    util::watch_stream,
};

/// Upper bound on rooms mirrored into the chat list. The unified inbox index (milestone 4)
/// replaces this with a database-backed, paged list.
const ROOM_LIST_LIMIT: usize = 500;

/// Name of the SDK store directory inside an account directory.
const STORE_DIR: &str = "store";

/// Everything a Matrix client needs from the app, shared by login flows and live accounts.
pub(crate) struct MatrixContext {
    pub(crate) keys: Arc<StoreKeys>,
    pub(crate) device_display_name: String,
    pub(crate) user_agent: String,
    pub(crate) oauth: OAuthClientConfig,
}

impl MatrixContext {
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

    async fn open_saved(
        &self,
        saved: &SavedSession,
        account_dir: &Path,
    ) -> Result<Client, CoreError> {
        let client = self
            .client_builder(
                &saved.homeserver_url,
                saved.sliding_sync,
                &account_dir.join(&saved.store_dir),
            )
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

    /// Takes over a client that a login flow just signed in and adds it to the registry.
    pub(crate) async fn add_account(
        &self,
        registry: &AccountRegistry,
        client: Client,
        new: NewAccount,
    ) -> Result<Account, CoreError> {
        let saved = SavedSession::capture(&client, STORE_DIR)?;
        SessionFile::new(new.handle().dir())
            .save(&self.keys, &saved)
            .await?;
        let network = MatrixNetwork::start(client, new.handle().clone(), self.keys.clone()).await?;
        info!("signed in to Matrix");
        registry.add(new, network).await
    }

    /// Moves the single account of the milestone 2 layout (`<data_dir>/matrix/session.bin` plus
    /// one store directory next to it) into the account registry, keeping the session and keys.
    pub(crate) async fn migrate_legacy(&self, legacy_dir: &Path, registry: &Arc<AccountRegistry>) {
        if !tokio::fs::try_exists(legacy_dir).await.unwrap_or(false) {
            return;
        }
        let result = async {
            let Some(mut saved) = SessionFile::new(legacy_dir).load(&self.keys).await else {
                return Ok(false);
            };
            let new = registry.begin(NetworkKind::Matrix).await?;
            tokio::fs::rename(
                legacy_dir.join(&saved.store_dir),
                new.handle().dir().join(STORE_DIR),
            )
            .await
            .map_err(|e| CoreError::storage(format!("cannot move the Matrix store: {e}")))?;
            saved.store_dir = STORE_DIR.to_owned();
            SessionFile::new(new.handle().dir())
                .save(&self.keys, &saved)
                .await?;
            new.commit().await.map(|()| true)
        }
        .await;
        match result {
            Ok(true) => info!("moved the Matrix account to the multi-account layout"),
            Ok(false) => {}
            Err(e) => warn!("cannot move the Matrix account to the new layout, sign in again: {e}"),
        }
        remove_dir(legacy_dir).await;
    }
}

#[async_trait]
impl Backend for MatrixContext {
    fn kind(&self) -> NetworkKind {
        NetworkKind::Matrix
    }

    async fn restore(&self, account: AccountHandle) -> Result<Arc<dyn Network>, CoreError> {
        let saved = SessionFile::new(account.dir())
            .load(&self.keys)
            .await
            .ok_or_else(|| CoreError::storage("no readable Matrix session"))?;
        let client = self.open_saved(&saved, account.dir()).await?;
        let network = MatrixNetwork::start(client, account, self.keys.clone()).await?;
        Ok(network)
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

/// A signed-in, syncing Matrix account.
pub(crate) struct MatrixNetwork {
    handle: AccountHandle,
    client: Client,
    sync_service: Arc<SyncService>,
    chats: watch::Receiver<Vec<ChatSummary>>,
    account: watch::Receiver<Account>,
    _tasks: Vec<AbortOnDrop<()>>,
}

impl MatrixNetwork {
    async fn start(
        client: Client,
        handle: AccountHandle,
        keys: Arc<StoreKeys>,
    ) -> Result<Arc<Self>, CoreError> {
        let sync_service = SyncService::builder(client.clone())
            .with_offline_mode()
            .build()
            .await
            .map_err(|e| CoreError::network(format!("cannot set up sync: {e}")))?;
        let sync_service = Arc::new(sync_service);

        let (chats_tx, chats) = watch::channel(Vec::new());
        let (account_tx, account) = watch::channel(describe_account(&client, &handle));
        let tasks = vec![
            runtime::spawn_guarded(mirror_room_list(
                sync_service.room_list_service(),
                handle.id().clone(),
                chats_tx,
            )),
            runtime::spawn_guarded(supervise_sync(sync_service.clone(), account_tx)),
            runtime::spawn_guarded(watch_session(client.clone(), handle.clone(), keys)),
        ];
        sync_service.start().await;

        Ok(Arc::new(Self {
            handle,
            client,
            sync_service,
            chats,
            account,
            _tasks: tasks,
        }))
    }
}

fn describe_account(client: &Client, handle: &AccountHandle) -> Account {
    Account {
        id: handle.id().to_string(),
        network: NetworkKind::Matrix,
        user_id: client
            .user_id()
            .map(ToString::to_string)
            .unwrap_or_default(),
        display_name: None,
        connection: ConnectionState::Connecting,
        details: AccountDetails::Matrix {
            device_id: client
                .device_id()
                .map(ToString::to_string)
                .unwrap_or_default(),
            homeserver_url: client.homeserver().to_string(),
        },
    }
}

#[async_trait]
impl Network for MatrixNetwork {
    fn id(&self) -> &Arc<str> {
        self.handle.id()
    }

    fn kind(&self) -> NetworkKind {
        NetworkKind::Matrix
    }

    fn as_any(&self) -> &dyn std::any::Any {
        self
    }

    fn account(&self) -> watch::Receiver<Account> {
        self.account.clone()
    }

    async fn sign_out(&self) {
        self.sync_service.stop().await;
        if let Err(e) = self.client.logout().await {
            warn!("server-side Matrix logout failed (local data is deleted anyway): {e}");
        }
    }

    async fn shutdown(&self) {
        self.sync_service.stop().await;
    }

    fn chats(&self) -> BoxStream<'static, Vec<ChatSummary>> {
        watch_stream(self.chats.clone())
    }

    async fn open_timeline(&self, chat_id: &str) -> Result<Arc<dyn NetworkTimeline>, CoreError> {
        let timeline = self
            .room(chat_id)?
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
        Ok(chat_summary(&room, self.handle.id()).await)
    }

    async fn respond_to_invite(&self, chat_id: &str, accept: bool) -> Result<(), CoreError> {
        let room = self.room(chat_id)?;
        if accept {
            room.join()
                .await
                .map_err(|e| room_error("cannot accept the invitation", e))
        } else {
            room.leave()
                .await
                .map_err(|e| room_error("cannot decline the invitation", e))
        }
    }
}

impl MatrixNetwork {
    fn room(&self, chat_id: &str) -> Result<Room, CoreError> {
        let room_id = RoomId::parse(chat_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad room id {chat_id}: {e}")))?;
        self.client
            .get_room(&room_id)
            .ok_or_else(|| CoreError::not_found(format!("room {chat_id}")))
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
async fn mirror_room_list(
    service: Arc<RoomListService>,
    account_id: Arc<str>,
    tx: watch::Sender<Vec<ChatSummary>>,
) {
    loop {
        if let Err(e) = mirror_room_list_once(&service, &account_id, &tx).await {
            warn!("room list stopped: {e}");
        }
        tokio::time::sleep(Duration::from_secs(5)).await;
    }
}

async fn mirror_room_list_once(
    service: &RoomListService,
    account_id: &Arc<str>,
    tx: &watch::Sender<Vec<ChatSummary>>,
) -> Result<(), CoreError> {
    let list = service
        .all_rooms()
        .await
        .map_err(|e| CoreError::network(format!("room list unavailable: {e}")))?;
    let (entries, controller) = list.entries_with_dynamic_adapters(ROOM_LIST_LIMIT);
    // Joined rooms and pending invitations.
    controller.set_filter(Box::new(filters::new_filter_non_left()));
    let mut entries = pin!(entries);

    // Rows mirror the SDK list index-for-index; only changed rooms are recomputed.
    let mut rows: Vec<ChatSummary> = Vec::new();
    while let Some(diffs) = entries.next().await {
        for diff in diffs {
            apply_room_diff(&mut rows, account_id, diff).await;
        }
        tx.send_replace(rows.clone());
    }
    Ok(())
}

async fn apply_room_diff(
    rows: &mut Vec<ChatSummary>,
    account_id: &Arc<str>,
    diff: VectorDiff<RoomListItem>,
) {
    match diff {
        VectorDiff::Append { values } => {
            for item in &values {
                rows.push(chat_summary(item, account_id).await);
            }
        }
        VectorDiff::Clear => rows.clear(),
        VectorDiff::PushFront { value } => rows.insert(0, chat_summary(&value, account_id).await),
        VectorDiff::PushBack { value } => rows.push(chat_summary(&value, account_id).await),
        VectorDiff::PopFront => {
            if !rows.is_empty() {
                rows.remove(0);
            }
        }
        VectorDiff::PopBack => {
            rows.pop();
        }
        VectorDiff::Insert { index, value } => {
            let summary = chat_summary(&value, account_id).await;
            rows.insert(index.min(rows.len()), summary);
        }
        VectorDiff::Set { index, value } => {
            let summary = chat_summary(&value, account_id).await;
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
                rows.push(chat_summary(item, account_id).await);
            }
        }
    }
}

fn count(n: u64) -> u32 {
    u32::try_from(n).unwrap_or(u32::MAX)
}

async fn chat_summary(room: &Room, account_id: &Arc<str>) -> ChatSummary {
    let name = room
        .cached_display_name()
        .map(|name| name.to_string())
        .unwrap_or_else(|| room.room_id().to_string());
    let (preview, last_activity_ms) = latest_preview(room).await;
    ChatSummary {
        chat: ChatRef {
            account_id: account_id.to_string(),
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
        invite: invite_details(room).await,
    }
}

async fn invite_details(room: &Room) -> Option<ChatInvite> {
    if room.state() != RoomState::Invited {
        return None;
    }
    Some(match room.invite_details().await {
        Ok(invite) => ChatInvite {
            inviter_name: invite
                .inviter
                .as_ref()
                .and_then(|member| member.display_name().map(ToOwned::to_owned)),
            inviter_id: Some(invite.inviter_id.to_string()),
        },
        Err(e) => {
            warn!(room_id = %room.room_id(), "cannot read invite details: {e}");
            ChatInvite {
                inviter_id: None,
                inviter_name: None,
            }
        }
    })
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
async fn supervise_sync(sync: Arc<SyncService>, tx: watch::Sender<Account>) {
    const MIN_BACKOFF: Duration = Duration::from_secs(2);
    const MAX_BACKOFF: Duration = Duration::from_secs(60);

    let mut states = sync.state();
    let mut backoff = MIN_BACKOFF;
    loop {
        let state = states.get();
        let connection = match &state {
            sync_service::State::Idle => ConnectionState::Connecting,
            sync_service::State::Running => ConnectionState::Connected,
            sync_service::State::Offline => ConnectionState::Offline,
            sync_service::State::Error(e) => ConnectionState::Error {
                message: e.to_string(),
            },
            sync_service::State::Terminated => ConnectionState::Error {
                message: "sync stopped".to_owned(),
            },
        };
        tx.send_if_modified(|account| {
            let changed = account.connection != connection;
            account.connection = connection;
            changed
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
async fn watch_session(client: Client, account: AccountHandle, keys: Arc<StoreKeys>) {
    let session_file = SessionFile::new(account.dir());
    let mut changes = client.subscribe_to_session_changes();
    loop {
        match changes.recv().await {
            Ok(SessionChange::TokensRefreshed) | Err(RecvError::Lagged(_)) => {
                let saved = SavedSession::capture(&client, STORE_DIR);
                let result = match saved {
                    Ok(saved) => session_file.save(&keys, &saved).await,
                    Err(e) => Err(e),
                };
                if let Err(e) = result {
                    warn!("cannot save refreshed Matrix tokens: {e}");
                }
            }
            Ok(SessionChange::UnknownToken(data)) => {
                warn!(soft_logout = data.soft_logout, "Matrix session was revoked");
                account.forget();
                return;
            }
            Err(RecvError::Closed) => return,
        }
    }
}
