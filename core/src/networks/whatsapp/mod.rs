//! WhatsApp backend: whatsapp-rust behind the [`Network`] trait, as a linked device.
//!
//! - [`WhatsAppContext`] restores saved accounts ([`Backend`]) and starts new links.
//! - [`WhatsAppNetwork`] is one account. While linked it runs a *session*: the whatsapp-rust client
//!   (which reconnects by itself) and an event loop that writes everything worth keeping into our
//!   [`MessageStore`]. A task mirrors the store's chat list; another imports history sync off the
//!   live event path.
//!
//! If the phone unlinks the device, the session ends for good: its keys are deleted, nothing is
//! retried, and the account shows as signed out (with its stored chats) until the user relinks.
//!
//! Each account's directory holds `whatsapp.db` (whatsapp-rust's session and Signal keys) and
//! `messages.db` (chats, messages and names, which whatsapp-rust doesn't keep). People are stored
//! under stable identity ids that cover both their phone-number JID and their LID (see
//! [`messages`]).

mod convert;
mod history;
mod http;
pub(crate) mod messages;
mod timeline;

use std::{
    any::Any,
    collections::{HashMap, HashSet},
    path::Path,
    sync::{
        Arc, Mutex as StdMutex, MutexGuard, PoisonError, RwLock, Weak,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    time::Duration,
};

use async_trait::async_trait;
use futures_util::stream::BoxStream;
use tokio::sync::{Mutex, mpsc, watch};
use tracing::{info, warn};
use whatsapp_rust::{
    Jid,
    pair_code::PairCodeOptions,
    prelude::{
        Bot, BotHandle, Client, Event, EventHandler, MessageBuilderExt, MessageInfo, SendOptions,
        wa,
    },
    types::{
        events::{DecryptFailMode, Receipt},
        presence::ReceiptType,
    },
    wacore::{stanza::groups::GroupNotificationAction, store::DevicePropsOverride},
    wacore_binary::JidExt,
};
use whatsapp_rust_sqlite_storage::SqliteStore;

use self::{
    convert::{Incoming, incoming, is_supported_chat, media_reference, message_body, phone_label},
    http::ReqwestHttpClient,
    messages::{ChatRow, MessageStore, NewMessage, Status, StoredBody},
};
use super::{Network, NetworkTimeline};
use crate::{
    accounts::{AccountHandle, AccountRegistry, Backend, NewAccount},
    api::types::{
        Account, AccountDetails, ChatPreview, ChatRef, ChatSummary, ConnectionState, EventContent,
        NetworkKind, QrMatrix, WhatsAppLinkEvent, WhatsAppLinkListener,
    },
    error::CoreError,
    runtime::{self, AbortOnDrop},
    util::watch_stream,
};

/// Upper bound on chats in the list; the unified inbox index (milestone 4) pages instead.
const CHAT_LIST_LIMIT: usize = 500;

/// How long to let store writes settle before rebuilding the chat list (history sync writes a
/// lot at once).
const CHAT_LIST_DEBOUNCE: Duration = Duration::from_millis(250);

/// How this device appears in WhatsApp's Linked devices list.
const DEVICE_NAME: &str = "Estuary";

const SESSION_DB: &str = "whatsapp.db";
const MESSAGES_DB: &str = "messages.db";

/// Keys in the message store's `meta` table: what we show for the account while unlinked.
const META_NUMBER: &str = "number";
const META_PUSH_NAME: &str = "push_name";

const UNLINKED: &str = "WhatsApp unlinked this device. Relink it to keep receiving messages.";

/// Restores saved WhatsApp accounts.
pub(crate) struct WhatsAppContext;

#[async_trait]
impl Backend for WhatsAppContext {
    fn kind(&self) -> NetworkKind {
        NetworkKind::WhatsApp
    }

    async fn restore(&self, account: AccountHandle) -> Result<Arc<dyn Network>, CoreError> {
        let network = WhatsAppNetwork::create(account).await?;
        if tokio::fs::try_exists(network.handle.dir().join(SESSION_DB))
            .await
            .unwrap_or(false)
        {
            network.start_session(None).await?;
            if network.client_opt().and_then(|c| c.pn()).is_none() {
                // An unfinished relink: nothing to connect with.
                network.drop_session(UNLINKED).await;
            }
        } else {
            network.set_connection(ConnectionState::SignedOut {
                message: UNLINKED.to_owned(),
            });
        }
        Ok(network)
    }
}

impl WhatsAppContext {
    /// Starts linking a new account. `listener` receives QR codes and the outcome; the network is
    /// only added to the registry once linking succeeds.
    pub(crate) async fn begin_link(
        registry: Arc<AccountRegistry>,
        listener: Arc<dyn WhatsAppLinkListener>,
    ) -> Result<Arc<WhatsAppNetwork>, CoreError> {
        let new = registry.begin(NetworkKind::WhatsApp).await?;
        let network = WhatsAppNetwork::create(new.handle().clone()).await?;
        network
            .start_session(Some(PendingLink {
                new: Some(new),
                previous_number: None,
                registry,
                listener,
            }))
            .await?;
        Ok(network)
    }

    /// Links an existing, unlinked account again.
    pub(crate) async fn relink(
        network: &Arc<dyn Network>,
        registry: Arc<AccountRegistry>,
        listener: Arc<dyn WhatsAppLinkListener>,
    ) -> Result<Arc<WhatsAppNetwork>, CoreError> {
        let network = network
            .as_any()
            .downcast_ref::<WhatsAppNetwork>()
            .and_then(|n| n.me.upgrade())
            .ok_or_else(|| CoreError::invalid_argument("not a WhatsApp account"))?;
        if network.client_opt().is_some() {
            return Err(CoreError::invalid_argument("this account is still linked"));
        }
        let previous_number =
            Some(network.account.borrow().user_id.clone()).filter(|number| !number.is_empty());
        network
            .start_session(Some(PendingLink {
                new: None,
                previous_number,
                registry,
                listener,
            }))
            .await?;
        Ok(network)
    }
}

/// A link in progress, and who to tell how it goes. `new` is the directory of a new account;
/// `None` when relinking an existing one.
struct PendingLink {
    new: Option<NewAccount>,
    /// Relinking: the number the stored chats belong to.
    previous_number: Option<String>,
    registry: Arc<AccountRegistry>,
    listener: Arc<dyn WhatsAppLinkListener>,
}

/// A running client. Dropping it stops the event loop.
struct Session {
    bot: BotHandle,
    _events: AbortOnDrop<()>,
}

/// One WhatsApp account (or a link in progress).
pub(crate) struct WhatsAppNetwork {
    /// Ourselves, for tasks and timelines (which must not keep the account alive).
    me: Weak<Self>,
    handle: AccountHandle,
    store: MessageStore,
    chats: watch::Receiver<Vec<ChatSummary>>,
    account: watch::Sender<Account>,
    /// The client of the current session; `None` while unlinked.
    client: RwLock<Option<Arc<Client>>>,
    session: Mutex<Option<Session>>,
    /// Bumped per session, so events still queued from an ended session are ignored.
    generation: AtomicU64,
    link: StdMutex<Option<PendingLink>>,
    /// Set while we sign out ourselves, so the resulting "logged out" event isn't mistaken for
    /// the phone unlinking us.
    signing_out: AtomicBool,
    /// Our own identity id, once linked.
    own_id: StdMutex<Option<String>>,
    /// Groups whose name we already tried to fetch in this session.
    named_groups: StdMutex<HashSet<String>>,
    history: mpsc::UnboundedSender<Arc<Event>>,
    tasks: StdMutex<Vec<AbortOnDrop<()>>>,
}

/// Hands every client event of one session to its event loop, in order. Runs inline on the
/// client's dispatch path, so it only enqueues.
struct Forwarder(mpsc::UnboundedSender<Arc<Event>>);

impl EventHandler for Forwarder {
    fn handle_event(&self, event: Arc<Event>) {
        let _ = self.0.send(event);
    }
}

fn locked<T>(mutex: &StdMutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl WhatsAppNetwork {
    /// The account without a session.
    async fn create(handle: AccountHandle) -> Result<Arc<Self>, CoreError> {
        let store = MessageStore::open(handle.dir().join(MESSAGES_DB)).await?;
        let account = Account {
            id: handle.id().to_string(),
            network: NetworkKind::WhatsApp,
            user_id: store.meta(META_NUMBER).await?.unwrap_or_default(),
            display_name: store.meta(META_PUSH_NAME).await?,
            connection: ConnectionState::Connecting,
            details: AccountDetails::WhatsApp { device_id: 0 },
        };
        let (chats_tx, chats) = watch::channel(Vec::new());
        let (history_tx, history_rx) = mpsc::unbounded_channel();
        let network = Arc::new_cyclic(|me| Self {
            me: me.clone(),
            handle,
            store,
            chats,
            account: watch::channel(account).0,
            client: RwLock::new(None),
            session: Mutex::new(None),
            generation: AtomicU64::new(0),
            link: StdMutex::new(None),
            signing_out: AtomicBool::new(false),
            own_id: StdMutex::new(None),
            named_groups: StdMutex::new(HashSet::new()),
            history: history_tx,
            tasks: StdMutex::new(Vec::new()),
        });
        locked(&network.tasks).extend([
            runtime::spawn_guarded(mirror_chats(
                network.store.clone(),
                network.handle.id().clone(),
                chats_tx,
            )),
            runtime::spawn_guarded(import_history(network.me.clone(), history_rx)),
        ]);
        Ok(network)
    }

    /// Starts a client on `whatsapp.db`: connects with the stored session, or (with no session)
    /// starts linking and reports to `link`.
    async fn start_session(self: &Arc<Self>, link: Option<PendingLink>) -> Result<(), CoreError> {
        let mut session = self.session.lock().await;
        if session.is_some() {
            return Err(CoreError::invalid_argument("WhatsApp is already running"));
        }
        let session_db = self.handle.dir().join(SESSION_DB);
        let backend = SqliteStore::new(&session_db.to_string_lossy())
            .await
            .map_err(|e| CoreError::storage(format!("cannot open the WhatsApp session: {e}")))?;
        let http = ReqwestHttpClient::new()
            .map_err(|e| CoreError::network(format!("cannot set up HTTP: {e}")))?;

        let generation = self.generation.fetch_add(1, Ordering::SeqCst) + 1;
        let (events_tx, events_rx) = mpsc::unbounded_channel();
        let bot = Bot::builder()
            .with_backend(backend)
            .with_http_client(http)
            // The name in the phone's Linked devices list is the OS name we register with; the
            // platform type only picks the icon (UNKNOWN: a generic one rather than a browser's).
            // Sent once, when linking.
            .with_device_props(
                DevicePropsOverride::new()
                    .with_os(DEVICE_NAME)
                    .with_platform_type(wa::device_props::PlatformType::UNKNOWN),
            )
            .with_event_handler(Forwarder(events_tx))
            .build()
            .await
            .map_err(|e| CoreError::network(format!("cannot start WhatsApp: {e}")))?;
        *self.client.write().unwrap_or_else(PoisonError::into_inner) = Some(bot.client());
        // Before connecting, so the first QR code reaches the listener.
        *locked(&self.link) = link;
        self.set_connection(ConnectionState::Connecting);
        let events = runtime::spawn_guarded(run_events(self.me.clone(), generation, events_rx));
        // Connects now, and reconnects by itself (with backoff) from now on.
        *session = Some(Session {
            bot: bot.spawn(),
            _events: events,
        });
        Ok(())
    }

    /// Stops the current session's client, if any.
    async fn end_session(&self) {
        let session = self.session.lock().await.take();
        *self.client.write().unwrap_or_else(PoisonError::into_inner) = None;
        self.generation.fetch_add(1, Ordering::SeqCst);
        if let Some(session) = session
            && tokio::time::timeout(Duration::from_secs(5), session.bot.shutdown())
                .await
                .is_err()
        {
            warn!("WhatsApp client did not stop in time");
        }
    }

    /// Ends the session for good: stops the client and deletes its keys, keeping stored chats.
    async fn drop_session(&self, message: &str) {
        self.end_session().await;
        delete_session_files(self.handle.dir()).await;
        self.set_connection(ConnectionState::SignedOut {
            message: message.to_owned(),
        });
    }

    fn client_opt(&self) -> Option<Arc<Client>> {
        self.client
            .read()
            .unwrap_or_else(PoisonError::into_inner)
            .clone()
    }

    fn client(&self) -> Result<Arc<Client>, CoreError> {
        self.client_opt()
            .ok_or_else(|| CoreError::not_signed_in("WhatsApp is unlinked; relink it in Settings"))
    }

    fn set_connection(&self, connection: ConnectionState) {
        self.account.send_if_modified(|account| {
            let changed = account.connection != connection;
            account.connection = connection;
            changed
        });
    }

    /// Updates the account from the client and remembers it for while we're unlinked.
    async fn refresh_account(&self) {
        let Some(client) = self.client_opt() else {
            return;
        };
        let Some(pn) = client.pn() else {
            return;
        };
        let number = phone_label(&pn.to_non_ad());
        let push_name = Some(client.push_name()).filter(|name| !name.is_empty());
        self.account.send_modify(|account| {
            account.user_id = number.clone();
            account.details = AccountDetails::WhatsApp {
                device_id: u32::from(pn.device),
            };
            if push_name.is_some() {
                account.display_name = push_name.clone();
            }
        });
        let _ = self.store.set_meta(META_NUMBER, number).await;
        if let Some(name) = push_name {
            let _ = self.store.set_meta(META_PUSH_NAME, name).await;
        }
    }

    /// Our own identity id (covering our phone number and LID).
    async fn own_id(&self) -> Result<String, CoreError> {
        if let Some(id) = locked(&self.own_id).clone() {
            return Ok(id);
        }
        let client = self.client()?;
        let pn = client
            .pn()
            .ok_or_else(|| CoreError::not_signed_in("WhatsApp isn't linked yet"))?;
        let mut forms = vec![pn.to_non_ad().to_string()];
        forms.extend(client.lid().map(|lid| lid.to_non_ad().to_string()));
        let id = self.store.resolve(forms).await?;
        *locked(&self.own_id) = Some(id.clone());
        Ok(id)
    }

    /// The stable id of the person (or group) `jid`, using `alt` (the other form WhatsApp sent
    /// along) or the client's LID↔phone-number mapping to tie both forms together.
    async fn identity(&self, jid: &Jid, alt: Option<&Jid>) -> Result<String, CoreError> {
        let jid = jid.to_non_ad();
        if !(jid.is_pn() || jid.is_lid()) {
            return Ok(jid.to_string());
        }
        let mut other = alt
            .map(Jid::to_non_ad)
            .filter(|alt| (alt.is_pn() || alt.is_lid()) && alt.is_pn() != jid.is_pn());
        if other.is_none()
            && let Some(client) = self.client_opt()
            && let Ok(Some(entry)) = client.get_lid_pn_entry(&jid).await
        {
            other = Some(if jid.is_lid() {
                Jid::pn(&*entry.phone_number)
            } else {
                Jid::lid(&*entry.lid)
            });
        }
        let mut forms = vec![jid];
        forms.extend(other);
        // Phone number first: it becomes the id of a new identity.
        forms.sort_by_key(|form| !form.is_pn());
        self.store
            .resolve(forms.iter().map(ToString::to_string).collect())
            .await
    }

    // --- Linking ---------------------------------------------------------------------------

    fn link_event(&self, event: WhatsAppLinkEvent) {
        if let Some(link) = locked(&self.link).as_ref() {
            link.listener.on_event(event);
        }
    }

    /// Ends an unfinished link: tells the listener, stops the client and cleans up.
    fn fail_link(&self, message: &str) {
        let Some(link) = locked(&self.link).take() else {
            return;
        };
        link.listener.on_event(WhatsAppLinkEvent::Failed {
            message: message.to_owned(),
        });
        let Some(this) = self.me.upgrade() else {
            return;
        };
        // Detached: ending the session stops the event loop this may be running on.
        runtime::handle().spawn(async move { this.abandon_link(link).await });
    }

    async fn abandon_link(&self, link: PendingLink) {
        if link.new.is_some() {
            // A new account: dropping `link` deletes its directory once the client stopped.
            self.end_session().await;
        } else {
            self.drop_session(UNLINKED).await;
        }
        drop(link);
    }

    /// Called when connected: if linking, the account is ready now.
    async fn finish_link(self: &Arc<Self>) {
        let linked = self.client_opt().and_then(|c| c.pn()).is_some();
        if !linked {
            return;
        }
        let Some(link) = locked(&self.link).take() else {
            return;
        };
        match link.new {
            Some(new) => {
                let network: Arc<dyn Network> = self.clone();
                match link.registry.add(new, network).await {
                    Ok(account) => {
                        info!("linked a WhatsApp account");
                        link.listener
                            .on_event(WhatsAppLinkEvent::Linked { account });
                    }
                    Err(e) => link.listener.on_event(WhatsAppLinkEvent::Failed {
                        message: e.to_string(),
                    }),
                }
            }
            None => {
                // Relinked. A different phone number is a different account: start afresh.
                let current = self.account.borrow().user_id.clone();
                if link
                    .previous_number
                    .is_some_and(|previous| previous != current)
                    && let Err(e) = self.store.clear().await
                {
                    warn!("cannot clear the previous WhatsApp account's chats: {e}");
                }
                *locked(&self.own_id) = None;
                self.refresh_account().await;
                info!("relinked a WhatsApp account");
                link.listener.on_event(WhatsAppLinkEvent::Linked {
                    account: self.account.borrow().clone(),
                });
            }
        }
    }

    pub(crate) async fn request_pair_code(&self, phone_number: &str) -> Result<String, CoreError> {
        if locked(&self.link).is_none() {
            return Err(CoreError::invalid_argument("not linking a device"));
        }
        let digits = convert::parse_phone_number(phone_number).ok_or_else(|| {
            CoreError::invalid_argument("enter your phone number with its country code")
        })?;
        let client = self.client()?;
        // The request needs the connection that is being set up in the background.
        client
            .wait_for_socket(Duration::from_secs(30))
            .await
            .map_err(|_| CoreError::network("can't reach WhatsApp; check your connection"))?;
        client
            .pair_with_code(PairCodeOptions {
                phone_number: digits,
                // The phone's "link this device?" prompt must name a browser and a real OS
                // ("Chrome (Android)"); WhatsApp rejects other names there.
                display_os: Some("Android".to_owned()),
                ..Default::default()
            })
            .await
            .map_err(|e| CoreError::network(format!("cannot get a pairing code: {e}")))
    }

    /// Abandons an unfinished link. Does nothing once linking has finished.
    pub(crate) async fn cancel_link(&self) {
        let link = locked(&self.link).take();
        if let Some(link) = link {
            self.abandon_link(link).await;
        }
    }

    // --- Events ----------------------------------------------------------------------------

    async fn on_event(self: &Arc<Self>, event: &Arc<Event>) {
        match &**event {
            Event::Connected(_) => {
                self.set_connection(ConnectionState::Connected);
                // Our account (number) is only known after the first connect of a new link.
                self.refresh_account().await;
                // The client announces itself as online on every connect, which would show us
                // online to contacts and silence notifications on the phone. Estuary isn't
                // "using WhatsApp" just by running.
                if let Some(client) = self.client_opt()
                    && let Err(e) = client.presence().set_unavailable().await
                {
                    warn!("cannot set WhatsApp presence: {e}");
                }
                self.finish_link().await;
                let this = self.clone();
                runtime::handle().spawn(async move { this.fetch_group_names().await });
            }
            Event::Disconnected(_) => self.set_connection(ConnectionState::Connecting),
            Event::PairingQrCode(qr) => {
                if let Some(qr_matrix) = qr_matrix(&qr.code) {
                    self.link_event(WhatsAppLinkEvent::QrCode {
                        qr: qr_matrix,
                        expires_in_ms: u64::try_from(qr.timeout.as_millis()).unwrap_or(u64::MAX),
                    });
                }
            }
            Event::PairSuccess(_) => self.link_event(WhatsAppLinkEvent::Pairing),
            Event::PairError(e) => self.fail_link(&format!("linking failed: {}", e.error)),
            Event::PairingQrCodesExhausted(_) => {
                self.fail_link("the QR code expired before it was scanned");
            }
            Event::LoggedOut(logout) => {
                if locked(&self.link).is_some() {
                    self.fail_link("WhatsApp refused to link this device");
                } else if !self.signing_out.load(Ordering::SeqCst) {
                    warn!(reason = ?logout.reason, "WhatsApp unlinked this device");
                    let this = self.clone();
                    runtime::handle().spawn(async move { this.drop_session(UNLINKED).await });
                }
            }
            Event::StreamReplaced(_) => self.set_connection(ConnectionState::Error {
                message: "this device's WhatsApp session was opened elsewhere".to_owned(),
            }),
            Event::TemporaryBan(ban) => self.set_connection(ConnectionState::Error {
                message: format!(
                    "WhatsApp temporarily banned this account ({:?}, {} hours left)",
                    ban.code,
                    ban.expire.num_hours()
                ),
            }),
            Event::ClientOutdated(_) => {
                let message = "WhatsApp no longer accepts this version of Estuary".to_owned();
                self.fail_link(&message);
                self.set_connection(ConnectionState::Error { message });
            }
            Event::ConnectFailure(failure) if !failure.reason.should_reconnect() => {
                let message = format!("WhatsApp refused the connection ({:?})", failure.reason);
                self.fail_link(&message);
                self.set_connection(ConnectionState::Error { message });
            }
            Event::Messages(batch) => {
                for message in batch.iter() {
                    let content = incoming(&message.message);
                    let media = match &content {
                        Incoming::New(body) => media_reference(&message.message, body),
                        _ => None,
                    };
                    if let Err(e) = self.ingest(&message.info, content, media).await {
                        warn!("cannot store a WhatsApp message: {e}");
                    }
                }
            }
            Event::UndecryptableMessage(failed) => {
                // WhatsApp asks the sender's device to retry; the real message then replaces
                // this placeholder. "Hide" marks messages WhatsApp itself doesn't show.
                if !matches!(failed.decrypt_fail_mode, DecryptFailMode::Hide) {
                    let body = if failed.is_unavailable {
                        StoredBody::Unsupported {
                            kind: "unavailable".to_owned(),
                        }
                    } else {
                        StoredBody::Pending
                    };
                    if let Err(e) = self.ingest(&failed.info, Incoming::New(body), None).await {
                        warn!("cannot store a WhatsApp placeholder: {e}");
                    }
                }
            }
            Event::Receipt(receipt) => {
                if let Err(e) = self.on_receipt(receipt).await {
                    warn!("cannot apply a WhatsApp receipt: {e}");
                }
            }
            Event::ContactUpdate(update) => {
                let alt = [&update.action.pn_jid, &update.action.lid_jid]
                    .into_iter()
                    .flatten()
                    .find_map(|jid| jid.parse::<Jid>().ok());
                let full_name = update.action.full_name.clone().filter(|n| !n.is_empty());
                let result = match self.identity(&update.jid, alt.as_ref()).await {
                    Ok(id) => self.store.set_contact(&id, full_name, None).await,
                    Err(e) => Err(e),
                };
                if let Err(e) = result {
                    warn!("cannot store a WhatsApp contact: {e}");
                }
            }
            Event::GroupUpdate(update) => {
                if let GroupNotificationAction::Subject { subject, .. } = &update.action
                    && let Err(e) = self
                        .store
                        .set_chat_name(&update.group_jid.to_non_ad().to_string(), subject)
                        .await
                {
                    warn!("cannot store a WhatsApp group name: {e}");
                }
            }
            // Large, and arrives in chunks over minutes: imported by its own task.
            Event::HistorySync(_) => {
                let _ = self.history.send(event.clone());
            }
            Event::SelfPushNameUpdated(_) => self.refresh_account().await,
            _ => {}
        }
    }

    /// Stores (or applies) one message.
    async fn ingest(
        self: &Arc<Self>,
        info: &MessageInfo,
        content: Incoming,
        media: Option<Vec<u8>>,
    ) -> Result<(), CoreError> {
        let source = &info.source;
        if !is_supported_chat(&source.chat) {
            return Ok(());
        }
        let wire_chat = source.chat.to_non_ad();
        let is_group = wire_chat.is_group();
        let chat = if is_group {
            wire_chat.to_string()
        } else {
            let alt = if source.is_from_me {
                source.recipient_alt.as_ref()
            } else {
                source.sender_alt.as_ref()
            };
            self.identity(&wire_chat, alt).await?
        };

        match content {
            Incoming::New(body) => {
                let sender = if source.is_from_me {
                    self.own_id().await?
                } else if is_group {
                    self.identity(&source.sender, source.sender_alt.as_ref())
                        .await?
                } else {
                    chat.clone()
                };
                let push_name = Some(info.push_name.clone()).filter(|n| !n.is_empty());
                if !source.is_from_me {
                    self.store
                        .set_contact(&sender, None, push_name.clone())
                        .await?;
                }
                self.store
                    .insert(
                        NewMessage {
                            chat: chat.clone(),
                            id: info.id.clone(),
                            sender,
                            sender_name: push_name,
                            from_me: source.is_from_me,
                            timestamp_ms: info.timestamp.timestamp_millis(),
                            body,
                            media,
                            status: if source.is_from_me {
                                Status::Sent
                            } else {
                                Status::Received
                            },
                            wire_chat: wire_chat.to_string(),
                            wire_sender: source.sender.to_non_ad().to_string(),
                            is_group,
                        },
                        !source.is_from_me,
                    )
                    .await?;
                if is_group {
                    self.name_group_later(&chat);
                }
            }
            // Message ids are random per message, so (chat, id) finds the edited message.
            Incoming::Edit { target, body } => {
                self.store.edit(&chat, &target, body).await?;
            }
            Incoming::Revoke { target } => {
                self.store.edit(&chat, &target, StoredBody::Revoked).await?;
            }
            Incoming::Ignore => {}
        }
        Ok(())
    }

    async fn on_receipt(&self, receipt: &Receipt) -> Result<(), CoreError> {
        let wire_chat = receipt.source.chat.to_non_ad();
        let chat = if wire_chat.is_group() {
            wire_chat.to_string()
        } else {
            self.identity(&wire_chat, receipt.source.sender_alt.as_ref())
                .await?
        };
        match receipt.r#type {
            ReceiptType::Delivered => {
                self.store
                    .apply_receipt(&chat, receipt.message_ids.clone(), Status::Delivered)
                    .await
            }
            ReceiptType::Read | ReceiptType::Played => {
                self.store
                    .apply_receipt(&chat, receipt.message_ids.clone(), Status::Read)
                    .await
            }
            // The user read the chat on another of their devices.
            ReceiptType::ReadSelf | ReceiptType::PlayedSelf => {
                self.store.mark_read(&chat).await.map(drop)
            }
            _ => Ok(()),
        }
    }

    /// Fetches the names of groups we don't have one for.
    async fn fetch_group_names(&self) {
        let (Ok(unnamed), Some(client)) = (self.store.unnamed_groups().await, self.client_opt())
        else {
            return;
        };
        if unnamed.is_empty() {
            return;
        }
        match client.groups().get_participating().await {
            Ok(groups) => {
                let names: HashMap<String, String> = groups
                    .into_values()
                    .map(|group| (group.id.to_non_ad().to_string(), group.subject))
                    .collect();
                for jid in unnamed {
                    if let Some(name) = names.get(&jid).filter(|n| !n.is_empty())
                        && let Err(e) = self.store.set_chat_name(&jid, name).await
                    {
                        warn!("cannot store a WhatsApp group name: {e}");
                    }
                    locked(&self.named_groups).insert(jid);
                }
            }
            Err(e) => warn!("cannot fetch WhatsApp groups: {e}"),
        }
    }

    /// Fetches the name of a group we just heard from, once per session.
    fn name_group_later(self: &Arc<Self>, jid: &str) {
        if !locked(&self.named_groups).insert(jid.to_owned()) {
            return;
        }
        let (this, jid) = (self.clone(), jid.to_owned());
        runtime::handle().spawn(async move {
            let (Ok(Some(chat)), Some(client), Ok(group)) = (
                this.store.chat(&jid).await,
                this.client_opt(),
                jid.parse::<Jid>(),
            ) else {
                return;
            };
            if chat.name.is_some() {
                return;
            }
            match client.groups().get_metadata(&group).await {
                Ok(metadata) if !metadata.subject.is_empty() => {
                    let _ = this.store.set_chat_name(&jid, &metadata.subject).await;
                }
                Ok(_) => {}
                Err(e) => warn!("cannot fetch a WhatsApp group's name: {e}"),
            }
        });
    }

    // --- Used by timelines -----------------------------------------------------------------

    pub(crate) async fn send_text(&self, chat: &str, text: String) -> Result<(), CoreError> {
        let client = self.client()?;
        let to: Jid = chat
            .parse()
            .map_err(|e| CoreError::invalid_argument(format!("bad chat id: {e}")))?;
        let own = self.own_id().await?;
        let id = client.generate_message_id();
        self.store
            .insert(
                NewMessage {
                    chat: chat.to_owned(),
                    id: id.clone(),
                    sender: own.clone(),
                    sender_name: None,
                    from_me: true,
                    timestamp_ms: chrono::Utc::now().timestamp_millis(),
                    body: StoredBody::Text { text: text.clone() },
                    media: None,
                    status: Status::Sending,
                    wire_chat: chat.to_owned(),
                    wire_sender: own,
                    is_group: to.is_group(),
                },
                false,
            )
            .await?;
        let sent = client
            .send_message_with_options(
                to,
                wa::Message::text(text),
                SendOptions::default().with_message_id(id.clone()),
            )
            .await;
        match sent {
            Ok(_) => self.store.set_status(chat, &id, Status::Sent, None).await,
            Err(e) => {
                let message = e.to_string();
                self.store
                    .set_status(chat, &id, Status::Failed, Some(message.clone()))
                    .await?;
                Err(CoreError::network(format!("message not sent: {message}")))
            }
        }
    }

    /// Marks the chat read here and sends read receipts for what arrived since.
    pub(crate) async fn mark_read(&self, chat: &str) -> Result<(), CoreError> {
        let pending = self.store.mark_read(chat).await?;
        let Some(client) = self.client_opt() else {
            return Ok(());
        };
        // One receipt per (chat, sender) as WhatsApp addressed them; senders only matter in groups.
        let mut grouped: HashMap<(String, String), Vec<String>> = HashMap::new();
        for (wire_chat, wire_sender, id) in pending {
            grouped
                .entry((wire_chat, wire_sender))
                .or_default()
                .push(id);
        }
        for ((wire_chat, wire_sender), ids) in grouped {
            let (Ok(chat_jid), Ok(sender_jid)) =
                (wire_chat.parse::<Jid>(), wire_sender.parse::<Jid>())
            else {
                continue;
            };
            let sender = chat_jid.is_group().then_some(&sender_jid);
            let ids: Vec<&str> = ids.iter().map(String::as_str).collect();
            if let Err(e) = client.mark_as_read(&chat_jid, sender, &ids).await {
                warn!("cannot send WhatsApp read receipts: {e}");
            }
        }
        Ok(())
    }
}

#[async_trait]
impl Network for WhatsAppNetwork {
    fn id(&self) -> &Arc<str> {
        self.handle.id()
    }

    fn kind(&self) -> NetworkKind {
        NetworkKind::WhatsApp
    }

    fn as_any(&self) -> &dyn Any {
        self
    }

    fn account(&self) -> watch::Receiver<Account> {
        self.account.subscribe()
    }

    async fn sign_out(&self) {
        self.signing_out.store(true, Ordering::SeqCst);
        if let Some(client) = self.client_opt()
            && tokio::time::timeout(Duration::from_secs(10), client.logout())
                .await
                .is_err()
        {
            // Removing the device from the phone's list is best effort when offline.
            warn!("WhatsApp unlink timed out; deleting local data anyway");
        }
        self.shutdown().await;
    }

    async fn shutdown(&self) {
        self.end_session().await;
        locked(&self.tasks).clear();
    }

    fn chats(&self) -> BoxStream<'static, Vec<ChatSummary>> {
        watch_stream(self.chats.clone())
    }

    async fn open_timeline(&self, chat_id: &str) -> Result<Arc<dyn NetworkTimeline>, CoreError> {
        let timeline =
            timeline::WhatsAppTimeline::open(self.me.clone(), self.store.clone(), chat_id).await?;
        Ok(timeline)
    }

    async fn start_chat(&self, address: &str) -> Result<ChatSummary, CoreError> {
        let client = self.client()?;
        let digits = convert::parse_phone_number(address).ok_or_else(|| {
            CoreError::invalid_argument("enter a phone number with its country code")
        })?;
        let jid = Jid::pn(digits.as_str());
        if client.pn().is_some_and(|own| own.user == jid.user) {
            return Err(CoreError::invalid_argument("that's your own number"));
        }
        let results = client
            .contacts()
            .is_on_whatsapp(std::slice::from_ref(&jid))
            .await
            .map_err(|e| {
                CoreError::network(format!("cannot look up {}: {e}", phone_label(&jid)))
            })?;
        let Some(found) = results.into_iter().find(|r| r.is_registered) else {
            return Err(CoreError::not_found(format!(
                "{} isn't on WhatsApp",
                phone_label(&jid)
            )));
        };
        let id = self.identity(&jid, found.lid.as_ref()).await?;
        self.store.ensure_chat(&id, false).await?;
        let row = self
            .store
            .chat(&id)
            .await?
            .ok_or_else(|| CoreError::storage("the new chat disappeared"))?;
        Ok(chat_summary(self.handle.id(), row))
    }

    async fn respond_to_invite(&self, _chat_id: &str, _accept: bool) -> Result<(), CoreError> {
        Err(CoreError::unsupported("WhatsApp has no invitations"))
    }
}

async fn delete_session_files(dir: &Path) {
    for name in [
        SESSION_DB.to_owned(),
        format!("{SESSION_DB}-wal"),
        format!("{SESSION_DB}-shm"),
    ] {
        if let Err(e) = tokio::fs::remove_file(dir.join(&name)).await
            && e.kind() != std::io::ErrorKind::NotFound
        {
            warn!("cannot delete the WhatsApp session file {name}: {e}");
        }
    }
}

fn qr_matrix(payload: &str) -> Option<QrMatrix> {
    let code = qrcode::QrCode::new(payload.as_bytes())
        .inspect_err(|e| warn!("cannot render the WhatsApp QR code: {e}"))
        .ok()?;
    Some(QrMatrix {
        size: u32::try_from(code.width()).ok()?,
        modules: code
            .to_colors()
            .into_iter()
            .map(|color| color == qrcode::Color::Dark)
            .collect(),
    })
}

/// A label for a person without a name: their phone number, or a generic one for LID-only.
pub(super) fn person_label(phone: Option<&str>, id: &str) -> String {
    phone
        .or(Some(id))
        .and_then(|jid| jid.parse::<Jid>().ok())
        .filter(Jid::is_pn)
        .map_or_else(|| "WhatsApp user".to_owned(), |jid| phone_label(&jid))
}

pub(crate) fn chat_summary(account_id: &Arc<str>, row: ChatRow) -> ChatSummary {
    let name = row
        .name
        .clone()
        .unwrap_or_else(|| person_label(row.phone.as_deref(), &row.jid));
    let preview = row.latest.as_ref().map(|message| ChatPreview {
        sender_name: (!message.from_me).then(|| {
            message
                .sender_name
                .clone()
                .unwrap_or_else(|| person_label(message.sender_phone.as_deref(), &message.sender))
        }),
        is_own: message.from_me,
        content: EventContent::Message {
            body: message_body(&message.body),
        },
    });
    ChatSummary {
        chat: ChatRef {
            account_id: account_id.to_string(),
            network: NetworkKind::WhatsApp,
            id: row.jid,
        },
        name,
        avatar_url: None,
        is_direct: !row.is_group,
        last_activity_ms: row.last_activity_ms.and_then(|ms| u64::try_from(ms).ok()),
        unread_count: row.unread_count,
        mention_count: 0,
        is_marked_unread: false,
        preview,
        invite: None,
    }
}

// --- Background tasks ---------------------------------------------------------------------------

async fn run_events(
    network: Weak<WhatsAppNetwork>,
    generation: u64,
    mut events: mpsc::UnboundedReceiver<Arc<Event>>,
) {
    while let Some(event) = events.recv().await {
        let Some(network) = network.upgrade() else {
            return;
        };
        if network.generation.load(Ordering::SeqCst) != generation {
            return;
        }
        network.on_event(&event).await;
    }
}

/// Imports history sync notifications one at a time, so live messages never wait behind them.
async fn import_history(
    network: Weak<WhatsAppNetwork>,
    mut events: mpsc::UnboundedReceiver<Arc<Event>>,
) {
    while let Some(event) = events.recv().await {
        let Some(network) = network.upgrade() else {
            return;
        };
        let Ok(own_id) = network.own_id().await else {
            continue;
        };
        if let Err(e) = history::import(&network.store, event, own_id).await {
            warn!("cannot import WhatsApp history: {e}");
        }
    }
}

/// Keeps `tx` equal to the stored chat list, rebuilt (debounced) whenever the store changes.
async fn mirror_chats(
    store: MessageStore,
    account_id: Arc<str>,
    tx: watch::Sender<Vec<ChatSummary>>,
) {
    use tokio::sync::broadcast::error::{RecvError, TryRecvError};

    let mut changes = store.changes();
    loop {
        match store.chats(CHAT_LIST_LIMIT).await {
            Ok(rows) => {
                tx.send_replace(
                    rows.into_iter()
                        .map(|row| chat_summary(&account_id, row))
                        .collect(),
                );
            }
            Err(e) => warn!("cannot load WhatsApp chats: {e}"),
        }
        if let Err(RecvError::Closed) = changes.recv().await {
            return;
        }
        tokio::time::sleep(CHAT_LIST_DEBOUNCE).await;
        while !matches!(
            changes.try_recv(),
            Err(TryRecvError::Empty | TryRecvError::Closed)
        ) {}
    }
}
