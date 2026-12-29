//! A whole account against a small mail server (`testing.rs`).

use std::{
    path::PathBuf,
    sync::{
        Arc,
        atomic::{AtomicU32, Ordering},
    },
    time::Duration,
};

use estuary_base::{
    accounts::{AccountHandle, AccountRegistry, Backend},
    api::{
        email::{EmailColors, EmailPerson, EmailPreview, EmailRecipients},
        types::{
            ChatSummary, ConnectionState, EventContent, FormattedText, GalleryKind, MediaKind,
            MediaUpload, MessageBody, NetworkKind, SendState, TimelineDiff, TimelineEvent,
            TimelineItem, TimelineItemContent,
        },
    },
    error::CoreError,
    networks::{Network, NetworkSpace, NetworkTimeline},
    secrets::StoreKeys,
};
use futures_util::{StreamExt, stream::BoxStream};
use tokio::time::timeout;

use crate::{
    EmailContext, EmailNetwork, SignIn,
    testing::{PASSWORD, Server, State, Trouble, mail},
};

mod microsoft;

const ME: &str = "me@example.org";
const WAIT: Duration = Duration::from_secs(15);

/// A device with one mailbox on it.
struct Device {
    dir: PathBuf,
    registry: Arc<AccountRegistry>,
    network: Arc<dyn Network>,
}

impl Drop for Device {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

fn context() -> EmailContext {
    EmailContext {
        keys: Arc::new(StoreKeys::derive(&[7u8; 32]).unwrap()),
    }
}

fn registry(dir: &std::path::Path) -> Arc<AccountRegistry> {
    let backend: Arc<dyn Backend> = Arc::new(context());
    AccountRegistry::new(dir.join("accounts"), vec![backend])
}

fn new_dir() -> PathBuf {
    static COUNT: AtomicU32 = AtomicU32::new(0);
    let name = format!(
        "estuary-email-{}-{}",
        std::process::id(),
        COUNT.fetch_add(1, Ordering::Relaxed)
    );
    std::env::temp_dir().join(name)
}

fn typed(server: &Server, password: &str) -> SignIn {
    SignIn {
        address: format!(" {} ", ME.to_uppercase()),
        password: password.to_owned(),
        sender_name: Some("Asha  Rao".to_owned()),
        settings: server.settings(),
    }
}

impl Device {
    async fn new(server: &Server) -> Self {
        let dir = new_dir();
        let registry = registry(&dir);
        let account = context()
            .sign_in(&registry, typed(server, PASSWORD))
            .await
            .unwrap();
        assert_eq!(account.user_id, ME);
        let network = registry.get(&account.id).unwrap();
        Self {
            dir,
            registry,
            network,
        }
    }

    /// The app is closed and opened again.
    async fn restart(&mut self) {
        self.network.shutdown().await;
        self.registry = registry(&self.dir);
        self.registry.restore().await.unwrap();
        self.network = self.registry.list().pop().unwrap();
    }

    fn email(&self) -> &EmailNetwork {
        self.network.as_any().downcast_ref().unwrap()
    }

    async fn chats(&self, what: &str, check: impl Fn(&[ChatSummary]) -> bool) -> Vec<ChatSummary> {
        let mut chats = self.network.chats();
        let mut last = Vec::new();
        let found = timeout(WAIT, async {
            loop {
                last = chats.next().await.unwrap();
                if check(&last) {
                    return;
                }
            }
        })
        .await;
        assert!(found.is_ok(), "{what}: not so in {last:?}");
        last
    }

    /// The user's folders, by where they are.
    async fn spaces(
        &self,
        what: &str,
        check: impl Fn(&[NetworkSpace]) -> bool,
    ) -> Vec<NetworkSpace> {
        let mut spaces = self.network.spaces();
        let mut last = Vec::new();
        let found = timeout(WAIT, async {
            loop {
                last = spaces.next().await.unwrap();
                if check(&last) {
                    return;
                }
            }
        })
        .await;
        assert!(found.is_ok(), "{what}: not so in {last:?}");
        last
    }

    async fn chat(&self, name: &str) -> ChatSummary {
        self.chats(name, |chats| chats.iter().any(|chat| chat.name == name))
            .await
            .into_iter()
            .find(|chat| chat.name == name)
            .unwrap()
    }

    /// Sends a mail the way the app does: as it was shown before.
    async fn send(&self, chat: &str, text: &str, uploads: Vec<MediaUpload>) -> EmailPreview {
        let text = written(text);
        let shown = self
            .email()
            .preview(chat, text.clone(), None)
            .await
            .unwrap();
        self.confirm(chat, text, uploads, &shown).await;
        shown
    }

    async fn confirm(
        &self,
        chat: &str,
        text: FormattedText,
        uploads: Vec<MediaUpload>,
        shown: &EmailPreview,
    ) {
        let (recipients, reply_to) = (shown.recipients.clone(), shown.reply_to.clone());
        self.email()
            .send(chat, text, uploads, recipients, reply_to)
            .await
            .unwrap();
    }

    async fn is(&self, what: &str, check: impl Fn(&ConnectionState) -> bool) {
        let mut account = self.network.account();
        timeout(WAIT, account.wait_for(|account| check(&account.connection)))
            .await
            .unwrap_or_else(|_| panic!("never {what}"))
            .unwrap();
    }

    /// Once the first sync is over.
    async fn synced(&self, server: &Server) {
        on(server, "the first sync", |state| {
            state.commands.iter().any(|command| command == "IDLE")
        })
        .await;
        let store = self.email().mailbox.store.clone();
        eventually("folders are read", async || {
            store
                .read(|conn| {
                    conn.query_row(
                        "SELECT count(*) FROM folders WHERE role <> 'trash' AND since_ms IS NULL",
                        [],
                        |row| row.get::<_, i64>(0),
                    )
                })
                .await
                .unwrap()
                == 0
        })
        .await;
    }
}

fn written(text: &str) -> FormattedText {
    FormattedText {
        body: text.to_owned(),
        html: None,
        markdown: false,
        emote: false,
    }
}

async fn eventually(what: &str, mut check: impl AsyncFnMut() -> bool) {
    let found = timeout(WAIT, async {
        while !check().await {
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    });
    assert!(found.await.is_ok(), "never: {what}");
}

/// Waits until something is so on the server.
async fn on(server: &Server, what: &str, check: impl Fn(&mut State) -> bool) {
    eventually(what, async || check(&mut server.state())).await;
}

/// An open chat.
struct Chat {
    id: String,
    timeline: Arc<dyn NetworkTimeline>,
    diffs: BoxStream<'static, Vec<TimelineDiff>>,
    items: Vec<TimelineItem>,
}

impl Chat {
    async fn open(device: &Device, name: &str) -> Self {
        let id = device.chat(name).await.chat.id;
        let timeline = device.network.open_timeline(&id).await.unwrap();
        Self {
            diffs: timeline.subscribe().await,
            timeline,
            id,
            items: Vec::new(),
        }
    }

    fn apply(&mut self, diff: TimelineDiff) {
        let items = &mut self.items;
        match diff {
            TimelineDiff::Reset { items: new } => *items = new,
            TimelineDiff::Append { items: new } => items.extend(new),
            TimelineDiff::PushFront { item } => items.insert(0, item),
            TimelineDiff::PushBack { item } => items.push(item),
            TimelineDiff::PopFront => drop(items.remove(0)),
            TimelineDiff::PopBack => drop(items.pop()),
            TimelineDiff::Insert { index, item } => items.insert(index as usize, item),
            TimelineDiff::Set { index, item } => items[index as usize] = item,
            TimelineDiff::Remove { index } => drop(items.remove(index as usize)),
            TimelineDiff::Truncate { length } => items.truncate(length as usize),
            TimelineDiff::Clear => items.clear(),
        }
    }

    fn events(&self) -> Vec<TimelineEvent> {
        self.items
            .iter()
            .filter_map(|item| match &item.content {
                TimelineItemContent::Event { event } => Some(event.clone()),
                _ => None,
            })
            .collect()
    }

    /// What's shown, for a test that failed.
    fn said(&self) -> Vec<(String, SendState)> {
        self.events()
            .iter()
            .map(|event| (text(event), event.send_state.clone()))
            .collect()
    }

    async fn until(
        &mut self,
        what: &str,
        check: impl Fn(&[TimelineEvent]) -> bool,
    ) -> Vec<TimelineEvent> {
        let found = timeout(WAIT, async {
            while self.items.is_empty() || !check(&self.events()) {
                for diff in self.diffs.next().await.unwrap() {
                    self.apply(diff);
                }
            }
        })
        .await;
        assert!(found.is_ok(), "{what}: not so in {:?}", self.said());
        self.events()
    }

    async fn texts(&mut self, wanted: &[&str]) -> Vec<TimelineEvent> {
        self.until(&format!("{wanted:?}"), |events| {
            events.iter().map(text).collect::<Vec<_>>() == wanted
        })
        .await
    }
}

fn text(event: &TimelineEvent) -> String {
    match &event.content {
        EventContent::Message {
            body: MessageBody::Text { text, .. },
        } => text.clone(),
        EventContent::Message {
            body: MessageBody::Media { caption, media, .. },
        } => format!(
            "[{}]{caption}",
            media
                .as_ref()
                .and_then(|media| media.filename.as_deref())
                .unwrap_or("?")
        ),
        other => panic!("{other:?}"),
    }
}

fn person(address: &str) -> EmailPerson {
    EmailPerson {
        address: address.to_owned(),
        name: None,
    }
}

fn from_ravi(id: &str, subject: &str, fields: &[&str], text: &str) -> String {
    mail(id, "Ravi <ravi@example.net>", ME, subject, fields, text)
}

fn upload(dir: &std::path::Path, name: &str, mimetype: &str, data: &[u8]) -> MediaUpload {
    std::fs::create_dir_all(dir).unwrap();
    let path = dir.join(name);
    std::fs::write(&path, data).unwrap();
    MediaUpload {
        path: path.to_str().unwrap().to_owned(),
        filename: name.to_owned(),
        mimetype: mimetype.to_owned(),
        kind: MediaKind::File,
        caption: None,
        caption_mentions: Vec::new(),
        width: None,
        height: None,
        duration_ms: None,
        is_voice: false,
        waveform: Vec::new(),
        thumbnail_path: None,
        thumbnail_width: None,
        thumbnail_height: None,
        reply_to: None,
        reply_from_chat: None,
        forwarded: false,
        forward_source: None,
        view_once: false,
    }
}

// --- Signing in --------------------------------------------------------------------------------

#[tokio::test]
async fn both_servers_must_accept_the_password() {
    let server = Server::usual().await;
    let dir = new_dir();
    let registry = registry(&dir);
    let refused = context().sign_in(&registry, typed(&server, "wrong")).await;
    assert!(
        matches!(refused, Err(CoreError::Authentication { .. })),
        "{refused:?}"
    );

    server.state().sending_password = Some("another".to_owned());
    let refused = context().sign_in(&registry, typed(&server, PASSWORD)).await;
    let Err(CoreError::Authentication { reason }) = refused else {
        panic!("{refused:?}")
    };
    assert!(
        reason.contains("sending") && reason.contains("not accepted"),
        "{reason}"
    );
    // Nothing is left of either.
    assert!(registry.list().is_empty());
    assert!(std::fs::read_dir(dir.join("accounts")).map_or(0, Iterator::count) == 0);
    let _ = std::fs::remove_dir_all(dir);
}

/// Two mailboxes side by side, each with its own mail; the same one twice is refused.
#[tokio::test]
async fn keeps_several_mailboxes_apart() {
    let (one, two) = (Server::usual().await, Server::usual().await);
    one.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    two.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    two.deliver("INBOX", &from_ravi("2", "Work", &[], "Meeting at ten."));
    let device = Device::new(&one).await;
    let first = device.chat("Lunch").await;

    let again = context()
        .sign_in(&device.registry, typed(&one, PASSWORD))
        .await;
    assert!(
        matches!(again, Err(CoreError::InvalidArgument { .. })),
        "{again:?}"
    );
    assert_eq!(device.registry.list().len(), 1);

    let mut other = typed(&two, PASSWORD);
    other.address = "work@estuary.test".to_owned();
    let account = context().sign_in(&device.registry, other).await.unwrap();
    assert_eq!(account.user_id, "work@estuary.test");
    let network = device.registry.get(&account.id).unwrap();
    let second = Device {
        dir: device.dir.clone(),
        registry: device.registry.clone(),
        network,
    };
    second.chat("Work").await;
    // The same mail in both is a chat in each, never the same one.
    let copy = second.chat("Lunch").await;
    assert_ne!(copy.chat, first.chat);
    assert_ne!(copy.chat.id, first.chat.id);
    assert_eq!(copy.chat.account_id, account.id);
}

#[tokio::test]
async fn a_changed_password_signs_out_and_a_new_one_back_in() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let device = Device::new(&server).await;
    device.chat("Lunch").await;

    server.state().password = "new-password".to_owned();
    server.hang_up();
    server.state().commands.clear();
    let mut account = device.network.account();
    let signed_out = timeout(WAIT, async {
        loop {
            let now = account.borrow_and_update().connection.clone();
            match now {
                ConnectionState::SignedOut { message } => return message,
                // Doesn't wait as long as it would by itself.
                ConnectionState::Offline => device.network.reconnect().await,
                _ => {}
            }
            account.changed().await.unwrap();
        }
    });
    assert!(signed_out.await.unwrap().contains("Invalid credentials"));
    // Once could be the server's bad moment.
    assert_eq!(server.state().commands, ["LOGIN"; 3]);
    // The mail is still here.
    device.chat("Lunch").await;
    assert!(
        device
            .email()
            .change_sign_in(Some("wrong".to_owned()), None)
            .await
            .is_err()
    );
    server.state().sending_password = None;
    device
        .email()
        .change_sign_in(Some("new-password".to_owned()), None)
        .await
        .unwrap();
    device
        .is("connected", |state| *state == ConnectionState::Connected)
        .await;
}

// --- Reading -----------------------------------------------------------------------------------

#[tokio::test]
async fn reads_a_mailbox_into_chats() {
    let server = Server::usual().await;
    server.deliver_flagged(
        "INBOX",
        &from_ravi("1", "Lunch", &[], "Hungry?"),
        &["\\Seen"],
        0,
    );
    server.deliver_flagged(
        "Sent",
        &mail(
            "2",
            ME,
            "ravi@example.net",
            "Re: Lunch",
            &["In-Reply-To: <1>"],
            "Very.",
        ),
        &["\\Seen"],
        0,
    );
    server.deliver(
        "INBOX",
        &from_ravi(
            "3",
            "Re: Lunch",
            &["In-Reply-To: <2>", "References: <1> <2>"],
            "Then come.",
        ),
    );
    server.deliver(
        "INBOX",
        &mail(
            "4",
            "News <news@shop.example>",
            ME,
            "50% off",
            &["List-Unsubscribe: <https://shop.example/u>"],
            "Buy.",
        ),
    );
    let mut device = Device::new(&server).await;
    let chats = device.chats("two chats", |chats| chats.len() == 2).await;
    let lunch = chats.iter().find(|chat| chat.name == "Lunch").unwrap();
    assert!(!lunch.is_low_priority && lunch.is_direct);
    let shop = chats.iter().find(|chat| chat.name == "50% off").unwrap();
    assert!(shop.is_low_priority);

    let mut chat = Chat::open(&device, "Lunch").await;
    let events = chat.texts(&["Hungry?", "Very.", "Then come."]).await;
    assert_eq!(
        events.iter().map(|e| e.is_own).collect::<Vec<_>>(),
        [false, true, false]
    );
    assert_eq!(device.chat("Lunch").await.unread_count, 1);
    device.synced(&server).await;

    // What's here isn't fetched again after a restart.
    server.state().commands.clear();
    device.restart().await;
    assert_eq!(
        device
            .chats("the same chats", |chats| chats.len() == 2)
            .await
            .len(),
        2
    );
    server.deliver("INBOX", &from_ravi("5", "Dinner", &[], "Still hungry?"));
    device.chat("Dinner").await;
    let whole = |command: &String| command.contains("BODY.PEEK[]");
    assert_eq!(
        server.state().commands.iter().filter(|c| whole(c)).count(),
        1
    );
}

/// An account put back from a backup is told so when it starts, once.
#[tokio::test]
async fn an_account_knows_it_comes_from_a_backup() {
    struct Told(EmailContext, Arc<AtomicU32>);

    #[async_trait::async_trait]
    impl Backend for Told {
        fn kind(&self) -> NetworkKind {
            self.0.kind()
        }

        async fn restore(&self, account: AccountHandle) -> Result<Arc<dyn Network>, CoreError> {
            if account.from_backup() {
                self.1.fetch_add(1, Ordering::Relaxed);
            }
            self.0.restore(account).await
        }
    }

    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let device = Device::new(&server).await;
    device.chat("Lunch").await;
    let id = device.network.id().clone();
    // As `BackupFile.kt` leaves it.
    let mark = device.dir.join("accounts").join(&*id).join("from-backup");
    std::fs::write(&mark, b"").unwrap();

    let times = Arc::new(AtomicU32::new(0));
    device.network.shutdown().await;
    for _ in 0..2 {
        let backend: Arc<dyn Backend> = Arc::new(Told(context(), times.clone()));
        let registry = AccountRegistry::new(device.dir.join("accounts"), vec![backend]);
        registry.restore().await.unwrap();
        let network = registry.get(&id).unwrap();
        assert_eq!(times.load(Ordering::Relaxed), 1);
        assert!(!mark.exists());
        network.shutdown().await;
    }
}

#[tokio::test]
async fn new_mail_is_told_once_and_only_when_it_matters() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("old", "Old", &[], "From before"));
    let device = Device::new(&server).await;
    let mut incoming = device.network.incoming();
    device.synced(&server).await;

    server.deliver(
        "INBOX",
        &mail(
            "n",
            "News <news@shop.example>",
            ME,
            "50% off",
            &["List-Unsubscribe: <https://shop.example/u>"],
            "Buy.",
        ),
    );
    device.chat("50% off").await;
    // Read on another device already.
    server.deliver_flagged(
        "INBOX",
        &from_ravi("read", "Read", &[], "Seen"),
        &["\\Seen"],
        0,
    );
    device.chat("Read").await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(
        (told.event_id.as_str(), told.chat_name.as_str()),
        ("1", "Lunch")
    );
    assert_eq!(told.sender_name.as_deref(), Some("Ravi"));
    assert!(told.is_mention && !told.is_direct);

    // Only copied: not the user's to answer.
    server.deliver(
        "INBOX",
        &mail(
            "2",
            "Ravi <ravi@example.net>",
            "zoe@example.net",
            "Plan",
            &[&format!("Cc: {ME}")],
            "For Zoe",
        ),
    );
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(told.event_id, "2");
    assert!(!told.is_mention);
}

#[tokio::test]
async fn new_mail_doesnt_wait_for_the_first_reading() {
    let server = Server::usual().await;
    for n in 0..120 {
        let id = n.to_string();
        server.deliver("INBOX", &from_ravi(&id, &format!("Mail {n}"), &[], "Hello"));
    }
    server.state().fetches_left = Some(1);
    let device = Device::new(&server).await;
    let mut incoming = device.network.incoming();
    device.chats("the newest", |chats| chats.len() == 50).await;
    server.deliver("INBOX", &from_ravi("new", "Lunch", &[], "Hungry?"));
    on(&server, "the device knows of it", |state| {
        let idle = state.commands.iter().filter(|command| *command == "IDLE");
        idle.count() >= 2
    })
    .await;
    tokio::time::sleep(Duration::from_millis(100)).await;
    // What was under way, and the new one; the oldest still have to wait.
    server.state().fetches_left = Some(2);
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(told.event_id, "new");
    let now = device
        .chats("lunch", |c| c.iter().any(|c| c.name == "Lunch"))
        .await;
    assert_eq!(now.len(), 101);
    server.state().fetches_left = None;
    device.chats("all", |chats| chats.len() == 121).await;
    device.synced(&server).await;
    server.deliver("INBOX", &from_ravi("next", "Tea", &[], "Later?"));
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(told.event_id, "next");
}

#[tokio::test]
async fn flags_go_both_ways() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    server.deliver("INBOX", &from_ravi("2", "Dinner", &[], "Later?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let lunch = device.chat("Lunch").await;
    assert_eq!(lunch.unread_count, 1);

    device.network.mark_chat_read(&lunch.chat.id).await.unwrap();
    on(&server, "read", |state| {
        state.has_flag("INBOX", "1", "\\Seen")
    })
    .await;
    assert!(!server.state().has_flag("INBOX", "2", "\\Seen"));
    device
        .network
        .set_marked_unread(&lunch.chat.id, true)
        .await
        .unwrap();
    on(&server, "unread", |state| {
        !state.has_flag("INBOX", "1", "\\Seen")
    })
    .await;

    let mut stars = device.network.star_changes();
    device
        .network
        .star(&lunch.chat.id, "1", true)
        .await
        .unwrap();
    on(&server, "starred", |state| {
        state.has_flag("INBOX", "1", "\\Flagged")
    })
    .await;

    // The other way.
    server.flag("INBOX", "2", "\\Seen", true);
    let is_read = |name: &'static str| {
        move |chats: &[ChatSummary]| chats.iter().any(|c| c.name == name && c.unread_count == 0)
    };
    device
        .chats("dinner read elsewhere", is_read("Dinner"))
        .await;
    server.flag("INBOX", "2", "\\Flagged", true);
    let star = timeout(WAIT, stars.next()).await.unwrap().unwrap();
    // Only what the app doesn't know: it starred the other one itself.
    assert!(format!("{star:?}").contains("Later?"), "{star:?}");
}

#[tokio::test]
async fn archives_and_deletes_on_the_server() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    server.deliver("INBOX", &from_ravi("2", "Dinner", &[], "Later?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let lunch = device.chat("Lunch").await.chat.id;
    let is_archived = |on: bool| {
        move |chats: &[ChatSummary]| {
            chats
                .iter()
                .any(|c| c.name == "Lunch" && c.is_low_priority == on)
        }
    };

    device.network.set_low_priority(&lunch, true).await.unwrap();
    on(&server, "archived", |state| state.ids("Archive") == ["1"]).await;
    assert_eq!(server.state().ids("INBOX"), ["2"]);
    device.chats("archived", is_archived(true)).await;
    device
        .network
        .set_low_priority(&lunch, false)
        .await
        .unwrap();
    on(&server, "back", |state| state.ids("INBOX") == ["2", "1"]).await;
    device.chats("back", is_archived(false)).await;

    // Another app archives it.
    server.move_mails("INBOX", &["1"], "Archive");
    device.network.reconnect().await;
    device.chats("archived elsewhere", is_archived(true)).await;

    let mut chat = Chat::open(&device, "Lunch").await;
    chat.texts(&["Hungry?"]).await;
    chat.timeline.delete("1", None).await.unwrap();
    on(&server, "in the bin", |state| state.ids("Trash") == ["1"]).await;
    device.chats("gone", |chats| chats.len() == 1).await;
    let dinner = device.chat("Dinner").await.chat.id;
    device.network.clear_chat(&dinner, true).await.unwrap();
    on(&server, "both in the bin", |state| {
        state.ids("Trash") == ["1", "2"]
    })
    .await;
    device.chats("all gone", <[_]>::is_empty).await;
}

#[tokio::test]
async fn a_bare_server_gets_the_folders_it_lacks() {
    let server = Server::bare().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    server.deliver("INBOX", &from_ravi("2", "Dinner", &[], "Later?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let lunch = device.chat("Lunch").await.chat.id;
    device.network.set_low_priority(&lunch, true).await.unwrap();
    on(&server, "archived", |state| {
        state.folders.iter().any(|folder| folder.name == "Archive") && state.ids("Archive") == ["1"]
    })
    .await;
    // Marked, for the server to erase.
    on(&server, "marked", |state| {
        state.has_flag("INBOX", "1", "\\Deleted")
    })
    .await;
    let archived =
        |chats: &[ChatSummary]| chats.iter().any(|c| c.name == "Lunch" && c.is_low_priority);
    device.chats("archived", archived).await;
    let dinner = device.chat("Dinner").await.chat.id;
    device.network.clear_chat(&dinner, true).await.unwrap();
    on(&server, "in the bin", |state| {
        state.folders.iter().any(|folder| folder.name == "Trash") && state.ids("Trash") == ["2"]
    })
    .await;
    // Neither comes back when all is read again.
    device.network.reconnect().await;
    device
        .is("connected", |state| *state == ConnectionState::Connected)
        .await;
    tokio::time::sleep(Duration::from_millis(500)).await;
    let chats = device.chats("one chat", |chats| chats.len() == 1).await;
    assert!(chats[0].is_low_priority);
}

#[tokio::test]
async fn folders_are_spaces() {
    let server = Server::usual().await;
    server.add_folders(&["Work", "Work/Caf&AOk-", "Empty", "Trips/Goa"]);
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    server.deliver("Work", &from_ravi("2", "Plan", &[], "Here it is."));
    server.deliver("Work/Caf&AOk-", &from_ravi("3", "Menu", &[], "Soup."));
    server.deliver("Trips/Goa", &from_ravi("4", "Beach", &[], "Sun."));
    let device = Device::new(&server).await;
    device.synced(&server).await;

    // One without chats isn't shown, and one whose parent isn't a folder has a longer name.
    let spaces = device.spaces("all", |spaces| spaces.len() == 3).await;
    let shown: Vec<(&str, bool, usize)> = spaces
        .iter()
        .map(|s| (s.name.as_str(), s.is_top_level, s.children.len()))
        .collect();
    assert_eq!(
        shown,
        [
            ("Trips/Goa", true, 1),
            ("Work", true, 2),
            ("Café", false, 1)
        ]
    );
    assert!(spaces[1].children.contains(&spaces[2].id));

    // Mail that's only there isn't in the inbox: it's quiet.
    let plan = device.chat("Plan").await;
    assert!(plan.is_low_priority);
    assert!(!device.chat("Lunch").await.is_low_priority);
    assert_eq!(spaces[1].children[0], plan.chat.id);

    let view = device.network.open_space(&spaces[1].id).await.unwrap();
    let inside = view.subscribe().next().await.unwrap();
    assert!(inside.complete);
    let inside: Vec<(&str, bool)> = inside
        .children
        .iter()
        .map(|child| (child.name.as_str(), child.is_space))
        .collect();
    assert_eq!(inside, [("Plan", false), ("Café", true)]);

    // In Chats if the user wants it there, without moving it on the server.
    device
        .network
        .set_low_priority(&plan.chat.id, false)
        .await
        .unwrap();
    let is_low = |low: bool| {
        move |chats: &[ChatSummary]| {
            chats
                .iter()
                .any(|c| c.name == "Plan" && c.is_low_priority == low)
        }
    };
    device.chats("in Chats", is_low(false)).await;
    device.network.mark_chat_read(&plan.chat.id).await.unwrap();
    on(&server, "read there", |state| {
        state.has_flag("Work", "2", "\\Seen")
    })
    .await;
    assert_eq!(server.state().ids("Work"), ["2"]);
    assert_eq!(server.state().ids("INBOX"), ["1"]);
    device
        .network
        .set_low_priority(&plan.chat.id, true)
        .await
        .unwrap();
    device.chats("quiet again", is_low(true)).await;

    // Another app files a mail, and deletes a folder.
    server.move_mails("INBOX", &["1"], "Work");
    server.act(|state| state.folders.retain(|folder| folder.name != "Trips/Goa"));
    device.network.reconnect().await;
    let spaces = device
        .spaces("changed", |spaces| {
            spaces.len() == 2 && spaces[0].children.len() == 3
        })
        .await;
    assert_eq!(spaces[0].name, "Work");
    device
        .chats("the folder's mail is gone", |chats| {
            chats.len() == 3 && chats.iter().all(|c| c.name != "Beach" && c.is_low_priority)
        })
        .await;

    let menu = device.chat("Menu").await.chat.id;
    device.network.delete_for_me(&menu, "3").await.unwrap();
    on(&server, "in the bin", |state| state.ids("Trash") == ["3"]).await;
    assert!(server.state().ids("Work/Caf&AOk-").is_empty());
    device.spaces("one left", |spaces| spaces.len() == 1).await;
}

#[tokio::test]
async fn labels_are_spaces() {
    let server = Server::gmail().await;
    server.add_folders(&["Family"]);
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    server.deliver("INBOX", &from_ravi("2", "Dinner", &[], "Still hungry?"));
    server.act(|state| state.copy_mails("INBOX", &["1"], "Family"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let lunch = device.chat("Lunch").await;
    assert!(!lunch.is_low_priority);
    let spaces = device.spaces("the label", |spaces| spaces.len() == 1).await;
    assert_eq!(spaces[0].name, "Family");
    assert_eq!(spaces[0].children, std::slice::from_ref(&lunch.chat.id));

    // Archived, it still has its label.
    device
        .network
        .set_low_priority(&lunch.chat.id, true)
        .await
        .unwrap();
    on(&server, "archived", |state| state.ids("INBOX") == ["2"]).await;
    assert_eq!(server.state().ids("Family"), ["1"]);
    device
        .network
        .set_low_priority(&lunch.chat.id, false)
        .await
        .unwrap();
    on(&server, "back", |state| state.ids("INBOX") == ["2", "1"]).await;
    assert_eq!(server.state().ids("Family"), ["1"]);
}

#[tokio::test]
async fn labels_are_not_copies() {
    let server = Server::gmail().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    server.deliver_flagged(
        "All",
        &from_ravi("0", "Breakfast", &[], "Early?"),
        &["\\Seen"],
        2,
    );
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let chats = device.chats("both", |chats| chats.len() == 2).await;
    let archived: Vec<bool> = ["Lunch", "Breakfast"]
        .iter()
        .map(|name| {
            chats
                .iter()
                .find(|c| c.name == *name)
                .unwrap()
                .is_low_priority
        })
        .collect();
    assert_eq!(archived, [false, true]);
    let mut chat = Chat::open(&device, "Lunch").await;
    chat.texts(&["Hungry?"]).await;

    let lunch = device.chat("Lunch").await.chat.id;
    device.network.set_low_priority(&lunch, true).await.unwrap();
    on(&server, "archived", |state| state.ids("INBOX").is_empty()).await;
    assert_eq!(server.state().ids("All"), ["1", "0"]);
    device
        .network
        .set_low_priority(&lunch, false)
        .await
        .unwrap();
    on(&server, "back", |state| state.ids("INBOX") == ["1"]).await;
    assert_eq!(server.state().ids("All"), ["1", "0"]);

    // The server keeps what it sends: no second copy.
    device.send(&chat.id, "Very.", Vec::new()).await;
    let events = chat
        .until("sent", |events| {
            events.len() == 2 && events[1].send_state == SendState::Sent
        })
        .await;
    assert!(events[1].is_own);
    on(&server, "one in Sent", |state| state.ids("Sent").len() == 1).await;
    device.network.reconnect().await;
    device
        .is("connected", |state| *state == ConnectionState::Connected)
        .await;
    tokio::time::sleep(Duration::from_millis(500)).await;
    assert_eq!(server.state().ids("Sent").len(), 1);
    chat.texts(&["Hungry?", "Very."]).await;

    device.network.clear_chat(&lunch, true).await.unwrap();
    on(&server, "in the bin", |state| state.ids("Trash").len() == 2).await;
    device.chats("gone", |chats| chats.len() == 1).await;
}

#[tokio::test]
async fn lost_connections_lose_nothing() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let mut incoming = device.network.incoming();
    server.hang_up();
    server.deliver("INBOX", &from_ravi("2", "Dinner", &[], "Later?"));
    // By itself, without being told to.
    device.chat("Dinner").await;
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(told.event_id, "2");
    device
        .is("connected", |state| *state == ConnectionState::Connected)
        .await;
}

#[tokio::test]
async fn a_folder_numbered_anew_changes_nothing_here() {
    let server = Server::usual().await;
    for (id, subject) in [("1", "Lunch"), ("2", "Dinner"), ("3", "Supper")] {
        server.deliver("INBOX", &from_ravi(id, subject, &[], "Hungry?"));
    }
    let device = Device::new(&server).await;
    let before = device.chats("all three", |chats| chats.len() == 3).await;
    device.synced(&server).await;
    let mut incoming = device.network.incoming();
    server.state().commands.clear();
    server.renumber("INBOX");
    let lunch = device.chat("Lunch").await.chat.id;
    on(&server, "read anew", |state| {
        state
            .commands
            .iter()
            .any(|command| command.contains("HEADER.FIELDS"))
    })
    .await;
    // The right mail is meant under its new number.
    device.network.mark_chat_read(&lunch).await.unwrap();
    on(&server, "read", |state| {
        state.has_flag("INBOX", "1", "\\Seen")
    })
    .await;
    assert!(!server.state().has_flag("INBOX", "3", "\\Seen"));
    let after = device
        .chats("lunch is read", |chats| {
            chats
                .iter()
                .any(|c| c.name == "Lunch" && c.unread_count == 0)
        })
        .await;
    let ids = |chats: &[ChatSummary]| {
        let mut ids: Vec<_> = chats.iter().map(|chat| chat.chat.id.clone()).collect();
        ids.sort();
        ids
    };
    assert_eq!(ids(&before), ids(&after));
    assert!(
        !server
            .state()
            .commands
            .iter()
            .any(|c| c.contains("BODY.PEEK[]"))
    );
    // None of it is news.
    assert!(
        timeout(Duration::from_millis(200), incoming.next())
            .await
            .is_err()
    );
}

#[tokio::test]
async fn deleted_elsewhere_is_gone_here() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    device.chat("Lunch").await;
    let mut removed = device.network.removed_messages();
    server.move_mails("INBOX", &["1"], "Trash");
    device.network.reconnect().await;
    let gone = timeout(WAIT, removed.next()).await.unwrap().unwrap();
    assert_eq!(gone.event_id, "1");
    device.chats("gone", <[_]>::is_empty).await;
}

#[tokio::test]
async fn older_mail_comes_when_asked_for() {
    let server = Server::usual().await;
    server.deliver_flagged(
        "Archive",
        &from_ravi("1", "Lunch", &[], "Hungry?"),
        &["\\Seen"],
        200,
    );
    server.deliver_flagged(
        "Archive",
        &from_ravi("0", "Breakfast", &[], "Early?"),
        &["\\Seen"],
        300,
    );
    server.deliver(
        "INBOX",
        &from_ravi("2", "Re: Lunch", &["References: <1>"], "Well?"),
    );
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let mut chat = Chat::open(&device, "Lunch").await;
    chat.texts(&["Well?"]).await;
    // Scrolling up gets what the thread began with.
    assert!(chat.timeline.paginate_backwards(20).await.unwrap());
    chat.texts(&["Hungry?", "Well?"]).await;
    assert_eq!(
        device
            .chats("one chat", |chats| !chats.is_empty())
            .await
            .len(),
        1
    );

    device.email().set_days(None).await.unwrap();
    device.chat("Breakfast").await;
    device.synced(&server).await;
    device.email().set_days(Some(30)).await.unwrap();
    device
        .chats("only the new one", |chats| chats.len() == 1)
        .await;
    chat.texts(&["Well?"]).await;
}

// --- Files -------------------------------------------------------------------------------------

/// A mail with a picture in its text and a file; `padding`: how big the file is.
fn with_files(id: &str, padding: usize) -> String {
    let file = "QUJD".repeat(padding / 4);
    let lines: Vec<&str> = file
        .as_bytes()
        .chunks(76)
        .map(|line| std::str::from_utf8(line).unwrap())
        .collect();
    from_ravi(
        id,
        "Report",
        &[
            "MIME-Version: 1.0",
            "Content-Type: multipart/mixed; boundary=\"outer\"",
        ],
        &format!(
            "--outer\r\nContent-Type: multipart/related; boundary=\"inner\"\r\n\r\n\
             --inner\r\nContent-Type: text/html; charset=utf-8\r\n\r\n\
             <p>Here it <b>is</b> <img src=\"cid:pic@x\"><img src=\"https://t.example/open.gif\"></p>\r\n\
             --inner\r\nContent-Type: image/png\r\nContent-ID: <pic@x>\r\n\
             Content-Transfer-Encoding: base64\r\n\r\niVBORw0KGgo=\r\n--inner--\r\n\
             --outer\r\nContent-Type: application/pdf; name=\"report.pdf\"\r\n\
             Content-Disposition: attachment; filename=\"report.pdf\"\r\n\
             Content-Transfer-Encoding: base64\r\n\r\n{}\r\n--outer--",
            lines.join("\r\n")
        ),
    )
}

#[tokio::test]
async fn files_load_when_opened() {
    // One mail that is fetched whole, and one that is too big for that.
    for (size, fetched_whole) in [(400, true), (400_000, false)] {
        let server = Server::usual().await;
        server.deliver("INBOX", &with_files("1", size));
        let device = Device::new(&server).await;
        let mut chat = Chat::open(&device, "Report").await;
        let events = chat.texts(&["Here it is", "[report.pdf]"]).await;
        let whole = server
            .state()
            .commands
            .iter()
            .any(|c| c.contains("BODY.PEEK[])"));
        assert_eq!(whole, fetched_whole);
        let EventContent::Message {
            body: MessageBody::Media {
                media: Some(media), ..
            },
        } = &events[1].content
        else {
            panic!("{events:?}")
        };
        let data = device.network.load_media(&media.source).await.unwrap();
        assert_eq!(data, "ABC".repeat(size / 4).as_bytes());

        let id = device.chat("Report").await.chat.id;
        let files = device
            .network
            .gallery(&id, GalleryKind::Files, None, 10)
            .await
            .unwrap();
        assert_eq!(files.items.len(), 1);

        // As it was sent: its own picture, but nothing from the internet until asked for.
        let page = device.email().original("1", false, None).await.unwrap();
        assert!(page.has_remote_pictures);
        assert!(page.html.contains("data:image/png;base64,iVBORw0KGgo="));
        assert!(
            page.html.contains("default-src 'none'; img-src data:;"),
            "{}",
            page.html
        );
        let page = device.email().original("1", true, None).await.unwrap();
        assert!(page.html.contains("img-src data: https:"), "{}", page.html);
        assert!(page.html.contains("https://t.example/open.gif"));
        // In the app's dark colours: from memory.
        let dark = EmailColors {
            background: 0x11_11_11,
            text: 0xee_ee_ee,
            link: 0x99_99_ff,
        };
        let page = device
            .email()
            .original("1", false, Some(dark))
            .await
            .unwrap();
        assert!(page.html.contains("background:#111111"), "{}", page.html);
        let source = chat.timeline.event_source("1").await.unwrap();
        assert!(source.starts_with("Message-ID: <1>"));

        // A connection that died meanwhile doesn't show.
        server.hang_up();
        device.network.load_media(&media.source).await.unwrap();
    }
}

// --- Sending -----------------------------------------------------------------------------------

#[tokio::test]
async fn an_answer_goes_to_everyone_and_into_sent() {
    let server = Server::usual().await;
    server.deliver(
        "INBOX",
        &mail(
            "1",
            "Ravi <ravi@example.net>",
            &format!("{ME}, Zoe <zoe@example.net>"),
            "Lunch",
            &["Cc: boss@example.com"],
            "Hungry?",
        ),
    );
    let mut device = Device::new(&server).await;
    device.synced(&server).await;
    let mut chat = Chat::open(&device, "Lunch").await;
    chat.texts(&["Hungry?"]).await;
    device.send(&chat.id, "Very.", Vec::new()).await;
    on(&server, "sent, with a copy", |state| {
        state.sent.len() == 1 && state.ids("Sent").len() == 1
    })
    .await;
    let sent = server.state().sent[0].clone();
    assert_eq!(sent.from, ME);
    let mut to = sent.to;
    to.sort();
    assert_eq!(
        to,
        ["boss@example.com", "ravi@example.net", "zoe@example.net"]
    );
    for line in [
        "From: Asha Rao <me@example.org>",
        "Subject: Re: Lunch",
        "In-Reply-To: <1>",
    ] {
        let line = format!("{line}\r\n").replace("Asha Rao", "\"Asha Rao\"");
        assert!(sent.raw.contains(&line), "{line} not in {}", sent.raw);
    }
    assert!(
        server
            .state()
            .has_flag("Sent", &server_id(&sent.raw), "\\Seen")
    );
    let events = chat
        .until("sent", |events| {
            events.len() == 2
                && events[1].send_state == SendState::Sent
                && events[1].event_id.is_some()
        })
        .await;
    assert_eq!(text(&events[1]), "Very.");

    // To someone else, once chosen, with files.
    let id = device.chat("Lunch").await.chat.id;
    let only_zoe = EmailRecipients {
        to: vec![person("ZOE@example.net")],
        ..EmailRecipients::default()
    };
    device
        .email()
        .set_recipients(&id, Some(only_zoe))
        .await
        .unwrap();
    let files = vec![
        upload(&device.dir, "menu.txt", "text/plain", b"Soup"),
        upload(&device.dir, "map.pdf", "application/pdf", b"%PDF-"),
    ];
    let shown = device.send(&chat.id, "", files).await;
    assert_eq!(shown.recipients.to[0].address, "zoe@example.net");
    assert_eq!((shown.subject.as_str(), shown.quote), ("Re: Lunch", None));
    on(&server, "the second is sent", |state| state.sent.len() == 2).await;
    assert_eq!(server.state().sent[1].to, ["zoe@example.net"]);
    let events = chat
        .texts(&["Hungry?", "Very.", "[menu.txt]", "[map.pdf]"])
        .await;

    // The copy in Sent is the same mail, after a restart too.
    on(&server, "both copies", |state| state.ids("Sent").len() == 2).await;
    device.restart().await;
    device
        .is("connected", |state| *state == ConnectionState::Connected)
        .await;
    let mut chat = Chat::open(&device, "Lunch").await;
    let again = chat
        .texts(&["Hungry?", "Very.", "[menu.txt]", "[map.pdf]"])
        .await;
    assert_eq!(again.len(), events.len());
    assert_eq!(server.state().sent.len(), 2);
    assert_eq!(server.state().ids("Sent").len(), 2);
}

/// What arrives while the user looks at a mail changes nothing about it, and nothing goes out in
/// any other way.
#[tokio::test]
async fn a_mail_goes_out_as_it_was_shown() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let mut chat = Chat::open(&device, "Lunch").await;
    chat.texts(&["Hungry?"]).await;
    let mine = written("Very.");
    let shown = device
        .email()
        .preview(&chat.id, mine.clone(), None)
        .await
        .unwrap();
    assert_eq!(shown.from.address, ME);
    assert_eq!(shown.recipients.to[0].address, "ravi@example.net");
    assert_eq!(shown.recipients.to[0].name.as_deref(), Some("Ravi"));
    let quote = shown.quote.as_ref().unwrap();
    assert_eq!(
        (quote.text.as_str(), shown.text.as_str()),
        ("Hungry?", "Very.")
    );

    let later = ["In-Reply-To: <1>", "Cc: boss@example.com"];
    server.deliver("INBOX", &from_ravi("2", "Re: Lunch", &later, "Or later?"));
    chat.texts(&["Hungry?", "Or later?"]).await;
    let mut hidden = shown.clone();
    hidden.recipients.bcc = vec![person("Zoe@Example.net")];
    device.confirm(&chat.id, mine, Vec::new(), &hidden).await;
    on(&server, "sent, with a copy", |state| {
        state.sent.len() == 1 && state.ids("Sent").len() == 1
    })
    .await;
    let sent = server.state().sent[0].clone();
    assert_eq!(sent.to, ["ravi@example.net", "zoe@example.net"]);
    assert!(sent.raw.contains("In-Reply-To: <1>\r\n"), "{}", sent.raw);
    assert!(sent.raw.contains("Hungry?") && !sent.raw.contains("Or later?"));
    assert!(!sent.raw.to_lowercase().contains("zoe"), "{}", sent.raw);
    // The user's own copy says who.
    let copy = server.state().folder("Sent").mails[0].raw.clone();
    let copy = crate::parse::read_header(&copy).unwrap();
    assert_eq!(copy.bcc, [person("zoe@example.net")]);
    let events = chat
        .until("sent", |events| {
            events.len() == 3 && events.iter().all(|e| e.send_state == SendState::Sent)
        })
        .await;
    let bcc: Vec<_> = events
        .iter()
        .flat_map(|event| event.email.clone().unwrap().bcc)
        .collect();
    assert_eq!(bcc, [person("zoe@example.net")]);

    let text = chat.timeline.send_text("Hi".to_owned(), Vec::new()).await;
    assert!(text.is_err());
    assert!(chat.timeline.toggle_reaction("1", "👍").await.is_err());
    assert_eq!(server.state().sent.len(), 1);
}

#[tokio::test]
async fn reactions_go_both_ways() {
    let server = Server::usual().await;
    server.deliver(
        "INBOX",
        &mail(
            "1",
            "Ravi <ravi@example.net>",
            &format!("{ME}, Zoe <zoe@example.net>"),
            "Lunch",
            &[],
            "Hungry?",
        ),
    );
    let mut device = Device::new(&server).await;
    device.synced(&server).await;
    let mut chat = Chat::open(&device, "Lunch").await;
    let events = chat.texts(&["Hungry?"]).await;
    assert!(events[0].email.as_ref().unwrap().can_react);
    let told = device.email().reaction_recipients("1").await.unwrap();
    assert_eq!(told.to.len(), 2);
    device.email().react("1", "👍").await.unwrap();
    let is_there = |events: &[TimelineEvent], wanted: &[(&str, u32, bool)]| {
        let shown = events[0].reactions.iter();
        events.len() == 1
            && shown
                .map(|group| (group.key.as_str(), group.count, group.is_own))
                .eq(wanted.iter().copied())
    };
    chat.until("shown at the mail", |events| {
        is_there(events, &[("👍", 1, true)])
    })
    .await;
    on(&server, "sent, with a copy", |state| {
        state.sent.len() == 1 && state.ids("Sent").len() == 1
    })
    .await;
    let sent = server.state().sent[0].clone();
    assert_eq!(sent.to, ["ravi@example.net", "zoe@example.net"]);
    assert!(sent.raw.contains("text/vnd.google.email-reaction+json"));
    // Not twice, and only emojis.
    assert!(device.email().react("1", "👍").await.is_err());
    assert!(device.email().react("1", "ok").await.is_err());

    // Someone else's is neither a message nor told about.
    let mut incoming = device.network.incoming();
    let reaction = |id: &str, from: &str, emoji: &str| {
        mail(
            id,
            from,
            ME,
            "Re: Lunch",
            &[
                "In-Reply-To: <1>",
                "MIME-Version: 1.0",
                "Content-Type: text/vnd.google.email-reaction+json; charset=utf-8",
                "Content-Transfer-Encoding: 8bit",
            ],
            &format!("{{\"emoji\":\"{emoji}\",\"version\":1}}"),
        )
    };
    server.deliver("INBOX", &reaction("r1", "Ravi <ravi@example.net>", "👍"));
    server.deliver("INBOX", &reaction("r2", "Zoe <zoe@example.net>", "🎉"));
    let all = [("👍", 2, true), ("🎉", 1, false)];
    chat.until("theirs too", |events| is_there(events, &all))
        .await;
    server.deliver("INBOX", &from_ravi("3", "Dinner", &[], "Later?"));
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(told.event_id, "3");

    // Read with the chat, and still there after a restart.
    device.network.mark_chat_read(&chat.id).await.unwrap();
    on(&server, "read", |state| {
        state.has_flag("INBOX", "r2", "\\Seen")
    })
    .await;
    device.restart().await;
    let mut chat = Chat::open(&device, "Lunch").await;
    chat.until("as before", |events| is_there(events, &all))
        .await;
}

fn server_id(raw: &str) -> String {
    crate::parse::read_header(raw.as_bytes()).unwrap().id
}

#[tokio::test]
async fn a_mail_cut_off_while_sending_isnt_sent_twice() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let mut chat = Chat::open(&device, "Lunch").await;
    let failed = |events: &[TimelineEvent]| {
        events
            .last()
            .is_some_and(|event| matches!(event.send_state, SendState::Failed { .. }))
    };

    // Nobody can tell whether it was sent: only the user can decide.
    server.state().trouble = Some(Trouble::LostAfter);
    device.send(&chat.id, "One", Vec::new()).await;
    let events = chat.until("unsure", failed).await;
    assert_eq!(server.state().sent.len(), 1);
    let one = events.last().unwrap().local_id.clone().unwrap();
    chat.timeline.discard_send(&one).await.unwrap();
    chat.texts(&["Hungry?"]).await;

    // The server put it in Sent: it was.
    server.state().keeps_sent = true;
    server.state().trouble = Some(Trouble::LostAfter);
    device.send(&chat.id, "Two", Vec::new()).await;
    chat.until("sent after all", |events| {
        events.len() == 2 && events[1].send_state == SendState::Sent
    })
    .await;
    assert_eq!(server.state().sent.len(), 2);

    // It never got there, and the user sends it again.
    server.state().trouble = Some(Trouble::LostBefore);
    device.send(&chat.id, "Three", Vec::new()).await;
    let events = chat.until("unsure again", failed).await;
    assert_eq!(server.state().sent.len(), 2);
    let three = events.last().unwrap().local_id.clone().unwrap();
    chat.timeline.retry_send(&three).await.unwrap();
    chat.until("sent now", |events| {
        events.len() == 3 && events[2].send_state == SendState::Sent
    })
    .await;
    assert_eq!(server.state().sent.len(), 3);
}

#[tokio::test]
async fn a_wrong_address_is_said() {
    let server = Server::usual().await;
    let device = Device::new(&server).await;
    server.state().unknown = Some("nobody@example.net".to_owned());
    let chat = device
        .network
        .start_chat("mailto:nobody@example.net?subject=Hello%20there")
        .await
        .unwrap();
    assert_eq!(chat.name, "Hello there");
    let mut open = Chat::open(&device, "Hello there").await;
    device.send(&open.id, "Anyone?", Vec::new()).await;
    let events = open
        .until("failed", |events| {
            events
                .iter()
                .any(|event| matches!(event.send_state, SendState::Failed { .. }))
        })
        .await;
    let SendState::Failed { error } = &events[0].send_state else {
        panic!()
    };
    assert!(
        error.contains("nobody@example.net") && error.contains("No such user"),
        "{error}"
    );

    // Someone else, then.
    let to = EmailRecipients {
        to: vec![person("zoe@example.net")],
        ..EmailRecipients::default()
    };
    device
        .email()
        .set_recipients(&chat.chat.id, Some(to))
        .await
        .unwrap();
    device.send(&open.id, "Hello Zoe", Vec::new()).await;
    on(&server, "sent", |state| state.sent.len() == 1).await;
    let sent = server.state().sent[0].clone();
    assert_eq!(sent.to, ["zoe@example.net"]);
    assert!(
        sent.raw.contains("Subject: Hello there\r\n"),
        "{}",
        sent.raw
    );
}

#[tokio::test]
async fn what_was_written_offline_goes_out_later() {
    let server = Server::usual().await;
    server.deliver("INBOX", &from_ravi("1", "Lunch", &[], "Hungry?"));
    let mut device = Device::new(&server).await;
    device.synced(&server).await;
    // A server that hangs up on every sign-in is as good as none.
    server.state().password = "not now".to_owned();
    server.hang_up();
    let mut chat = Chat::open(&device, "Lunch").await;
    device.send(&chat.id, "Very.", Vec::new()).await;
    chat.until("waiting", |events| {
        events.len() == 2 && events[1].send_state == SendState::Sending
    })
    .await;
    device.restart().await;
    server.state().password = PASSWORD.to_owned();
    device.network.reconnect().await;
    on(&server, "sent", |state| state.sent.len() == 1).await;
    let mut chat = Chat::open(&device, "Lunch").await;
    chat.until("sent", |events| {
        events.len() == 2 && events[1].send_state == SendState::Sent
    })
    .await;
}

// --- Low priority ------------------------------------------------------------------------------

#[tokio::test]
async fn senders_can_be_moved() {
    let server = Server::usual().await;
    let news = |id: &str, subject: &str| {
        mail(
            id,
            "News <news@shop.example>",
            ME,
            subject,
            &["List-Unsubscribe: <https://shop.example/u>"],
            "Buy.",
        )
    };
    server.deliver("INBOX", &news("1", "50% off"));
    let device = Device::new(&server).await;
    device.synced(&server).await;
    let chat = device.chat("50% off").await;
    assert!(chat.is_low_priority);
    let senders = device.email().senders(&chat.chat.id).await.unwrap();
    assert!(senders.is_low_priority);
    assert_eq!(senders.people[0].address, "news@shop.example");
    let mut incoming = device.network.incoming();
    let addresses = vec!["news@shop.example".to_owned()];
    device.email().move_senders(addresses, false).await.unwrap();
    device
        .chats("moved", |chats| {
            chats.iter().all(|chat| !chat.is_low_priority)
        })
        .await;
    // Later mail follows, and is told about.
    server.deliver("INBOX", &news("2", "60% off"));
    assert!(!device.chat("60% off").await.is_low_priority);
    let told = timeout(WAIT, incoming.next()).await.unwrap().unwrap();
    assert_eq!(told.event_id, "2");
    // One thread at a time, too: archived, and back in the inbox.
    let sale = device.chat("60% off").await.chat.id;
    device.network.set_low_priority(&sale, true).await.unwrap();
    device
        .chats("archived", |chats| {
            chats
                .iter()
                .any(|chat| chat.name == "60% off" && chat.is_low_priority)
        })
        .await;
    let addresses = vec!["news@shop.example".to_owned()];
    device.email().move_senders(addresses, true).await.unwrap();
    device.network.set_low_priority(&sale, false).await.unwrap();
    device
        .chats("one kept", |chats| {
            chats
                .iter()
                .all(|chat| chat.is_low_priority != (chat.name == "60% off"))
        })
        .await;
}

#[tokio::test]
async fn gmail_knows_which_mass_mail_matters() {
    let offer = |id: &str, more: &[&str]| {
        let one_click = "List-Unsubscribe-Post: List-Unsubscribe=One-Click";
        let link = "List-Unsubscribe: <https://jobs.example/u>";
        mail(
            id,
            "Jobs <hello@jobs.example>",
            ME,
            id,
            &[&[link, one_click], more].concat(),
            "Look.",
        )
    };
    for (server, is_gmail) in [
        (Server::gmail().await, true),
        (Server::usual().await, false),
    ] {
        server.deliver("INBOX", &offer("Interview", &["X-Test-Wanted: yes"]));
        server.deliver("INBOX", &offer("Course", &[]));
        let device = Device::new(&server).await;
        device.synced(&server).await;
        assert_eq!(device.chat("Interview").await.is_low_priority, !is_gmail);
        assert!(device.chat("Course").await.is_low_priority);
    }
}
