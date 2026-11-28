//! WhatsApp message persistence. whatsapp-rust keeps only session and crypto state (no message
//! history), so chats, messages and contact names live in our own database, `messages.db` in the
//! account directory.
//!
//! **Identities.** WhatsApp addresses a person by phone number (`…@s.whatsapp.net`) or by LID
//! (`…@lid`), and the same person shows up under both. Every form we see is recorded in
//! `identities` and mapped to one stable id: the first form we saw, the phone number when known.
//! Chats with a person, message senders and contacts all use that id, so one person is one chat.
//! If two ids turn out to be the same person (a mapping learned late), they are merged.
//!
//! Every write notifies [`MessageStore::changes`] with the affected chat, which drives the chat
//! list and open timelines.

use std::sync::Arc;

use rusqlite::{Connection, OptionalExtension, Row, Transaction, params};
use serde::{Deserialize, Serialize};
use tokio::sync::broadcast;

use crate::{
    api::types::TextSpan,
    error::CoreError,
    search::{self, MessageQuery},
    store::Database,
};

// One schema for a fresh 0.1 install. From here on migrations are append-only: add a new entry
// at the end, never edit or insert before an existing one (stores past it would skip it).
const MIGRATIONS: &[&str] = &[r"
    CREATE TABLE identities (
        -- A JID form (phone number or LID, no device).
        wire TEXT PRIMARY KEY NOT NULL,
        -- The stable id it maps to.
        id TEXT NOT NULL
    );
    CREATE INDEX identities_by_id ON identities (id);
    CREATE TABLE chats (
        -- An identity id (direct chats) or a group JID.
        jid TEXT PRIMARY KEY NOT NULL,
        -- Group subject; direct chats take their name from contacts.
        name TEXT,
        is_group INTEGER NOT NULL,
        last_activity_ms INTEGER,
        unread_count INTEGER NOT NULL DEFAULT 0,
        -- Pinned (favourite) and archived (low priority), as on the phone.
        pinned INTEGER NOT NULL DEFAULT 0,
        archived INTEGER NOT NULL DEFAULT 0,
        -- The community a group belongs to.
        parent TEXT,
        -- Marked unread by the user (here or on the phone).
        marked_unread INTEGER NOT NULL DEFAULT 0
    );
    CREATE TABLE communities (
        jid TEXT PRIMARY KEY NOT NULL,
        name TEXT,
        member_count INTEGER
    );
    CREATE TABLE messages (
        chat TEXT NOT NULL,
        id TEXT NOT NULL,
        -- Identity id of the sender (our own for our messages).
        sender TEXT NOT NULL,
        -- Push name the sender had when the message arrived.
        sender_name TEXT,
        from_me INTEGER NOT NULL,
        timestamp_ms INTEGER NOT NULL,
        -- JSON of StoredBody.
        body TEXT NOT NULL,
        edited INTEGER NOT NULL DEFAULT 0,
        status INTEGER NOT NULL,
        error TEXT,
        -- Chat and sender exactly as WhatsApp addressed them, for receipts.
        wire_chat TEXT NOT NULL,
        wire_sender TEXT NOT NULL,
        -- Incoming message whose read receipt has not been sent yet.
        receipt_pending INTEGER NOT NULL DEFAULT 0,
        -- For media: the encoded message carrying media key, direct path and hashes, so the file
        -- can be downloaded later (or re-requested once its URL expired). For polls: the poll
        -- with the secret its votes are encrypted with.
        media BLOB,
        -- The searchable text, indexed by messages_fts.
        search_text TEXT GENERATED ALWAYS AS (
            CASE json_extract(body, '$.type')
                WHEN 'text' THEN json_extract(body, '$.text')
                WHEN 'media' THEN json_extract(body, '$.caption')
                WHEN 'poll' THEN json_extract(body, '$.question')
            END
        ) VIRTUAL,
        -- JSON of StoredReply: the message this one quotes.
        reply_to TEXT,
        -- Message ids are unique per chat and sender.
        UNIQUE (chat, sender, id)
    );
    CREATE INDEX messages_by_time ON messages (chat, timestamp_ms);
    -- Full-text search, kept in step by triggers. The tokenizer must match `search::TOKENIZER`.
    CREATE VIRTUAL TABLE messages_fts USING fts5(
        search_text, content = 'messages', content_rowid = 'rowid',
        tokenize = 'unicode61 remove_diacritics 2'
    );
    CREATE TRIGGER messages_fts_insert AFTER INSERT ON messages BEGIN
        INSERT INTO messages_fts (rowid, search_text) VALUES (new.rowid, new.search_text);
    END;
    CREATE TRIGGER messages_fts_delete AFTER DELETE ON messages BEGIN
        INSERT INTO messages_fts (messages_fts, rowid, search_text)
            VALUES ('delete', old.rowid, old.search_text);
    END;
    CREATE TRIGGER messages_fts_update AFTER UPDATE OF body ON messages BEGIN
        INSERT INTO messages_fts (messages_fts, rowid, search_text)
            VALUES ('delete', old.rowid, old.search_text);
        INSERT INTO messages_fts (rowid, search_text) VALUES (new.rowid, new.search_text);
    END;
    CREATE TABLE contacts (
        -- Identity id.
        jid TEXT PRIMARY KEY NOT NULL,
        -- Name in the user's address book (app state sync, history sync).
        full_name TEXT,
        -- Name the contact chose for themselves.
        push_name TEXT
    );
    CREATE TABLE meta (
        key TEXT PRIMARY KEY NOT NULL,
        value TEXT NOT NULL
    );
    -- Who read our messages, and when.
    CREATE TABLE receipts (
        chat TEXT NOT NULL,
        id TEXT NOT NULL,
        -- Identity id of the reader.
        reader TEXT NOT NULL,
        timestamp_ms INTEGER NOT NULL,
        PRIMARY KEY (chat, id, reader)
    ) WITHOUT ROWID;
    -- Muted chats (from the phone): no notifications until `until_ms`, or ever if -1.
    CREATE TABLE mutes (
        chat TEXT PRIMARY KEY,
        until_ms INTEGER NOT NULL
    ) WITHOUT ROWID;
    -- Poll votes, decrypted: each voter's current choice (answer names, JSON).
    CREATE TABLE poll_votes (
        chat TEXT NOT NULL,
        poll TEXT NOT NULL,
        voter TEXT NOT NULL,
        options TEXT NOT NULL,
        timestamp_ms INTEGER NOT NULL,
        PRIMARY KEY (chat, poll, voter)
    ) WITHOUT ROWID;
    CREATE TABLE pins (
        chat TEXT NOT NULL,
        id TEXT NOT NULL,
        timestamp_ms INTEGER NOT NULL,
        PRIMARY KEY (chat, id)
    ) WITHOUT ROWID;
    -- Earlier versions of edited messages.
    CREATE TABLE edits (
        chat TEXT NOT NULL,
        id TEXT NOT NULL,
        body TEXT NOT NULL,
        timestamp_ms INTEGER NOT NULL
    );
    CREATE INDEX edits_message ON edits (chat, id);
    -- Reactions: one per sender and message.
    CREATE TABLE reactions (
        chat TEXT NOT NULL,
        target TEXT NOT NULL,
        sender TEXT NOT NULL,
        emoji TEXT NOT NULL,
        timestamp_ms INTEGER NOT NULL,
        PRIMARY KEY (chat, target, sender)
    ) WITHOUT ROWID;
"];

/// The link preview a text message came with.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct StoredLinkPreview {
    pub(crate) url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) description: Option<String>,
    /// A small JPEG of the page.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) thumbnail: Option<Vec<u8>>,
}

/// A shared contact card as stored.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct StoredContact {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) name: Option<String>,
    pub(crate) vcard: String,
}

/// Message content as stored. Kept independent of both the wire format and the UniFFI types.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub(crate) enum StoredBody {
    Text {
        text: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        preview: Option<StoredLinkPreview>,
    },
    Media {
        kind: StoredMedia,
        caption: Option<String>,
        /// File details, when the message had them.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        info: Option<StoredMediaInfo>,
    },
    Poll {
        question: String,
        /// Answer names (WhatsApp votes refer to them).
        #[serde(default, skip_serializing_if = "Vec::is_empty")]
        options: Vec<String>,
        #[serde(default)]
        max_selections: u32,
    },
    /// A place (one without coordinates is `Media` of kind `Location`).
    Location {
        latitude: f64,
        longitude: f64,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        name: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        address: Option<String>,
        /// A live location (its updates go to the phone only).
        #[serde(default, skip_serializing_if = "std::ops::Not::not")]
        live: bool,
    },
    /// Contact cards (ones without a vCard are `Media` of kind `Contact`).
    Contacts {
        contacts: Vec<StoredContact>,
    },
    /// Couldn't be decrypted yet; WhatsApp retries, and the real message replaces this.
    Pending,
    /// Deleted for everyone.
    Revoked,
    Unsupported {
        kind: String,
    },
}

/// File details of a media message, for showing it before it is downloaded.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub(crate) struct StoredMediaInfo {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) mimetype: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) file_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) size: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) width: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) height: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) seconds: Option<u32>,
    #[serde(default)]
    pub(crate) voice: bool,
    /// Voice note loudness, 0 to 100 per sample.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub(crate) waveform: Vec<u8>,
    /// The message carries a small preview image.
    #[serde(default)]
    pub(crate) thumbnail: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum StoredMedia {
    Image,
    Video,
    Audio,
    Document,
    Sticker,
    Location,
    Contact,
}

/// The message a reply quotes, as quoted.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub(crate) struct StoredReply {
    pub(crate) id: String,
    /// Identity id of the quoted message's sender, when known.
    pub(crate) sender: Option<String>,
    #[serde(default)]
    pub(crate) from_me: bool,
    pub(crate) body: Option<StoredBody>,
}

/// A group from the server's list of the groups we're in.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct GroupInfo {
    pub(crate) jid: String,
    pub(crate) name: String,
    /// The community it belongs to.
    pub(crate) parent: Option<String>,
    /// A community itself (its groups are linked to it).
    pub(crate) is_community: bool,
    pub(crate) member_count: Option<u32>,
}

/// A community and its groups that we are in.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct CommunityRow {
    pub(crate) jid: String,
    pub(crate) name: Option<String>,
    pub(crate) member_count: Option<u32>,
    pub(crate) groups: Vec<String>,
}

/// One reaction to message `target`.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct ReactionRow {
    pub(crate) target: String,
    pub(crate) sender: String,
    /// Address-book or push name of the sender.
    pub(crate) name: Option<String>,
    pub(crate) phone: Option<String>,
    pub(crate) emoji: String,
}

/// Someone who read message `id`.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct ReceiptRow {
    pub(crate) id: String,
    pub(crate) reader: String,
    /// Address-book or push name.
    pub(crate) name: Option<String>,
    pub(crate) phone: Option<String>,
    pub(crate) timestamp_ms: i64,
}

/// A contact matching [`MessageStore::search_contacts`].
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct ContactRow {
    pub(crate) jid: String,
    pub(crate) name: Option<String>,
    /// Their phone-number JID, if known.
    pub(crate) phone: Option<String>,
}

/// What a reply needs to know about the message it quotes.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct QuotedRow {
    pub(crate) sender: String,
    pub(crate) wire_sender: String,
    pub(crate) from_me: bool,
    pub(crate) body: StoredBody,
}

/// Delivery state of a message (ours, or [`Status::Received`] for incoming ones).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Status {
    Failed = -1,
    Sending = 0,
    Sent = 1,
    Delivered = 2,
    Read = 3,
    Received = 10,
}

impl Status {
    fn from_i64(value: i64) -> Self {
        match value {
            -1 => Self::Failed,
            0 => Self::Sending,
            1 => Self::Sent,
            2 => Self::Delivered,
            3 => Self::Read,
            _ => Self::Received,
        }
    }
}

/// A message to insert. `chat` and `sender` are identity ids (or a group JID).
#[derive(Debug, Clone)]
pub(crate) struct NewMessage {
    pub(crate) chat: String,
    pub(crate) id: String,
    pub(crate) sender: String,
    pub(crate) sender_name: Option<String>,
    pub(crate) from_me: bool,
    pub(crate) timestamp_ms: i64,
    pub(crate) body: StoredBody,
    pub(crate) media: Option<Vec<u8>>,
    pub(crate) status: Status,
    pub(crate) wire_chat: String,
    pub(crate) wire_sender: String,
    pub(crate) is_group: bool,
    pub(crate) reply_to: Option<StoredReply>,
}

/// What [`MessageStore::insert`] did.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Inserted {
    New,
    /// Replaced a "waiting for this message" placeholder.
    Replaced,
    Duplicate,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct MessageRow {
    pub(crate) rowid: i64,
    pub(crate) id: String,
    pub(crate) sender: String,
    /// Address-book name, else the push name.
    pub(crate) sender_name: Option<String>,
    /// The sender's phone-number JID, if known.
    pub(crate) sender_phone: Option<String>,
    pub(crate) from_me: bool,
    pub(crate) timestamp_ms: i64,
    pub(crate) body: StoredBody,
    pub(crate) edited: bool,
    pub(crate) status: Status,
    pub(crate) error: Option<String>,
    pub(crate) reply_to: Option<StoredReply>,
    /// Address-book or push name of the quoted message's sender.
    pub(crate) reply_sender_name: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) struct ChatRow {
    pub(crate) jid: String,
    /// Group subject, or the contact's address-book or push name.
    pub(crate) name: Option<String>,
    /// For direct chats: the phone-number JID, if known.
    pub(crate) phone: Option<String>,
    pub(crate) is_group: bool,
    pub(crate) last_activity_ms: Option<i64>,
    pub(crate) unread_count: u32,
    pub(crate) pinned: bool,
    pub(crate) archived: bool,
    pub(crate) marked_unread: bool,
    pub(crate) latest: Option<MessageRow>,
}

/// A message found by [`MessageStore::search`].
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct FoundMessage {
    pub(crate) chat: String,
    pub(crate) id: String,
    pub(crate) sender: String,
    /// Address-book name, else the push name.
    pub(crate) sender_name: Option<String>,
    /// The sender's phone-number JID, if known.
    pub(crate) sender_phone: Option<String>,
    pub(crate) from_me: bool,
    pub(crate) timestamp_ms: i64,
    pub(crate) snippet: Vec<TextSpan>,
}

/// A chat from history sync. Identities are resolved on import.
#[derive(Debug, Clone)]
pub(crate) struct ImportedChat {
    /// Group JID, or the person's JID forms (phone number first).
    pub(crate) forms: Vec<String>,
    pub(crate) name: Option<String>,
    pub(crate) is_group: bool,
    pub(crate) last_activity_ms: Option<i64>,
    pub(crate) unread_count: u32,
    pub(crate) pinned: bool,
    pub(crate) archived: bool,
    /// `chat` is ignored; `sender` holds the sender's wire JID, resolved on import (ours for
    /// our own messages, already an identity id).
    pub(crate) messages: Vec<NewMessage>,
}

/// A read receipt to send: `(wire chat, wire sender, message id)`.
pub(crate) type PendingReceipt = (String, String, String);

#[derive(Clone)]
pub(crate) struct MessageStore {
    db: Database,
    changes: broadcast::Sender<Arc<str>>,
}

impl MessageStore {
    pub(crate) async fn open(path: std::path::PathBuf) -> Result<Self, CoreError> {
        Ok(Self {
            db: Database::open(path, MIGRATIONS).await?,
            changes: broadcast::channel(256).0,
        })
    }

    /// The id of every chat that changed, as it changes. Lagging receivers should reload all.
    pub(crate) fn changes(&self) -> broadcast::Receiver<Arc<str>> {
        self.changes.subscribe()
    }

    fn changed(&self, chat: &str) {
        let _ = self.changes.send(Arc::from(chat));
    }

    /// The stable id for a person known by `forms` (JIDs without device, phone number first).
    /// Records the forms, and merges ids that turn out to be the same person.
    pub(crate) async fn resolve(&self, forms: Vec<String>) -> Result<String, CoreError> {
        let (id, merged) = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let result = resolve_tx(&tx, &forms)?;
                tx.commit()?;
                Ok(result)
            })
            .await?;
        for old in merged {
            self.changed(&old);
            self.changed(&id);
        }
        Ok(id)
    }

    /// Stores a message and updates its chat. `counts_as_unread`: an incoming message the user
    /// hasn't seen.
    pub(crate) async fn insert(
        &self,
        message: NewMessage,
        counts_as_unread: bool,
    ) -> Result<Inserted, CoreError> {
        let chat = message.chat.clone();
        let outcome = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let outcome = insert_tx(&tx, &message, counts_as_unread)?;
                if outcome == Inserted::New {
                    touch_chat(&tx, &message.chat, message.is_group, message.timestamp_ms)?;
                    if counts_as_unread {
                        tx.execute(
                            "UPDATE chats SET unread_count = unread_count + 1 WHERE jid = ?1",
                            [&message.chat],
                        )?;
                    } else if message.from_me {
                        // Answered (from here or another device): the chat has been read.
                        clear_unread(&tx, &message.chat)?;
                    }
                }
                tx.commit()?;
                Ok(outcome)
            })
            .await?;
        if outcome != Inserted::Duplicate {
            self.changed(&chat);
        }
        Ok(outcome)
    }

    /// Imports chats and messages from history sync in one transaction, without touching what's
    /// already stored. `own_id`: our identity id, for our messages.
    pub(crate) async fn import(&self, chats: Vec<ImportedChat>) -> Result<(), CoreError> {
        let changed = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let mut changed = Vec::with_capacity(chats.len());
                for chat in chats {
                    let jid = if chat.is_group {
                        chat.forms.first().cloned().unwrap_or_default()
                    } else {
                        resolve_tx(&tx, &chat.forms)?.0
                    };
                    if jid.is_empty() {
                        continue;
                    }
                    tx.execute(
                        "INSERT INTO chats (jid, name, is_group, last_activity_ms, unread_count,
                             pinned, archived)
                         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
                         ON CONFLICT (jid) DO UPDATE SET
                             name = COALESCE(chats.name, excluded.name),
                             last_activity_ms = MAX(COALESCE(chats.last_activity_ms, 0),
                                                    COALESCE(excluded.last_activity_ms, 0)),
                             unread_count = MAX(chats.unread_count, excluded.unread_count),
                             pinned = excluded.pinned,
                             archived = excluded.archived",
                        params![
                            jid,
                            chat.name.clone().filter(|_| chat.is_group),
                            chat.is_group,
                            chat.last_activity_ms,
                            chat.unread_count,
                            chat.pinned,
                            chat.archived
                        ],
                    )?;
                    if !chat.is_group
                        && let Some(name) = chat.name.clone()
                    {
                        set_contact_tx(&tx, &jid, Some(name), None)?;
                    }
                    for mut message in chat.messages {
                        message.chat = jid.clone();
                        if !message.from_me {
                            message.sender = if chat.is_group {
                                resolve_tx(&tx, std::slice::from_ref(&message.sender))?.0
                            } else {
                                jid.clone()
                            };
                        }
                        if insert_tx(&tx, &message, false)? == Inserted::New {
                            touch_chat(&tx, &jid, chat.is_group, message.timestamp_ms)?;
                        }
                    }
                    changed.push(jid);
                }
                tx.commit()?;
                Ok(changed)
            })
            .await?;
        for jid in changed {
            self.changed(&jid);
        }
        Ok(())
    }

    pub(crate) async fn set_status(
        &self,
        chat: &str,
        id: &str,
        status: Status,
        error: Option<String>,
    ) -> Result<(), CoreError> {
        let (chat_owned, id) = (chat.to_owned(), id.to_owned());
        let changed = self
            .db
            .call(move |conn| {
                // Statuses only move forward (a late "delivered" must not undo "read"), except
                // that a failure is always recorded.
                conn.execute(
                    "UPDATE messages SET status = ?3, error = ?4
                     WHERE chat = ?1 AND id = ?2 AND from_me = 1
                       AND (status < ?3 OR status = -1 OR ?3 = -1)",
                    params![chat_owned, id, status as i64, error],
                )
            })
            .await?;
        if changed > 0 {
            self.changed(chat);
        }
        Ok(())
    }

    /// Applies a receipt for our messages `ids` in `chat`.
    pub(crate) async fn apply_receipt(
        &self,
        chat: &str,
        ids: Vec<String>,
        status: Status,
    ) -> Result<(), CoreError> {
        let chat_owned = chat.to_owned();
        let changed = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let mut changed = 0;
                for id in &ids {
                    changed += tx.execute(
                        "UPDATE messages SET status = ?3
                         WHERE chat = ?1 AND id = ?2 AND from_me = 1 AND status >= 0
                           AND status < ?3",
                        params![chat_owned, id, status as i64],
                    )?;
                }
                tx.commit()?;
                Ok(changed)
            })
            .await?;
        if changed > 0 {
            self.changed(chat);
        }
        Ok(())
    }

    /// Replaces the body of message `id` (an edit, or a deletion with [`StoredBody::Revoked`]).
    /// Message ids are random per message, so the chat and id identify it. Returns `false` if it
    /// isn't stored.
    pub(crate) async fn edit(
        &self,
        chat: &str,
        id: &str,
        body: StoredBody,
    ) -> Result<bool, CoreError> {
        let (chat_owned, id) = (chat.to_owned(), id.to_owned());
        let edited = !matches!(body, StoredBody::Revoked);
        let json = to_json(&body)?;
        let changed = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                // Keep the text it had, for the edit history.
                if edited {
                    tx.execute(
                        "INSERT INTO edits (chat, id, body, timestamp_ms)
                         SELECT chat, id, body, CAST(strftime('%s', 'now') AS INTEGER) * 1000
                         FROM messages WHERE chat = ?1 AND id = ?2",
                        params![chat_owned, id],
                    )?;
                }
                let changed = tx.execute(
                    "UPDATE messages SET body = ?3, edited = ?4, media = NULL
                     WHERE chat = ?1 AND id = ?2",
                    params![chat_owned, id, json, edited],
                )?;
                tx.commit()?;
                Ok(changed)
            })
            .await?;
        if changed > 0 {
            self.changed(chat);
        }
        Ok(changed > 0)
    }

    /// Marks the chat read; returns the read receipts still to send for it.
    pub(crate) async fn mark_read(&self, chat: &str) -> Result<Vec<PendingReceipt>, CoreError> {
        let chat_owned = chat.to_owned();
        let (pending, changed) = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let pending = {
                    let mut stmt = tx.prepare(
                        "SELECT wire_chat, wire_sender, id FROM messages
                         WHERE chat = ?1 AND receipt_pending = 1",
                    )?;
                    stmt.query_map([&chat_owned], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
                        .collect::<rusqlite::Result<Vec<PendingReceipt>>>()?
                };
                let changed = clear_unread(&tx, &chat_owned)?;
                tx.commit()?;
                Ok((pending, changed))
            })
            .await?;
        if changed {
            self.changed(chat);
        }
        Ok(pending)
    }

    /// Makes sure a chat exists (starting a new conversation).
    pub(crate) async fn ensure_chat(&self, jid: &str, is_group: bool) -> Result<(), CoreError> {
        let jid_owned = jid.to_owned();
        let inserted = self
            .db
            .call(move |conn| {
                conn.execute(
                    "INSERT OR IGNORE INTO chats (jid, is_group) VALUES (?1, ?2)",
                    params![jid_owned, is_group],
                )
            })
            .await?;
        if inserted > 0 {
            self.changed(jid);
        }
        Ok(())
    }

    pub(crate) async fn set_chat_name(&self, jid: &str, name: &str) -> Result<(), CoreError> {
        let (jid_owned, name) = (jid.to_owned(), name.to_owned());
        let changed = self
            .db
            .call(move |conn| {
                conn.execute(
                    "UPDATE chats SET name = ?2 WHERE jid = ?1 AND name IS NOT ?2",
                    params![jid_owned, name],
                )
            })
            .await?;
        if changed > 0 {
            self.changed(jid);
        }
        Ok(())
    }

    /// Records a contact's names (`jid` is an identity id). `None` leaves a name unchanged.
    pub(crate) async fn set_contact(
        &self,
        jid: &str,
        full_name: Option<String>,
        push_name: Option<String>,
    ) -> Result<(), CoreError> {
        if full_name.is_none() && push_name.is_none() {
            return Ok(());
        }
        let jid_owned = jid.to_owned();
        let changed = self
            .db
            .call(move |conn| set_contact_tx(conn, &jid_owned, full_name, push_name))
            .await?;
        if changed {
            // Names show in the chat list (direct chats) and timelines (group senders).
            self.changed(jid);
        }
        Ok(())
    }

    /// Records push names from history sync: `(JID as WhatsApp sent it, name)`.
    pub(crate) async fn set_push_names(
        &self,
        names: Vec<(String, String)>,
    ) -> Result<(), CoreError> {
        let changed = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let mut changed = Vec::new();
                for (wire, name) in names {
                    let (id, _) = resolve_tx(&tx, std::slice::from_ref(&wire))?;
                    if set_contact_tx(&tx, &id, None, Some(name))? {
                        changed.push(id);
                    }
                }
                tx.commit()?;
                Ok(changed)
            })
            .await?;
        for id in changed {
            self.changed(&id);
        }
        Ok(())
    }

    pub(crate) async fn chat(&self, jid: &str) -> Result<Option<ChatRow>, CoreError> {
        let jid = jid.to_owned();
        self.db
            .call(move |conn| {
                conn.query_row(&format!("{CHAT_QUERY} WHERE c.jid = ?1"), [&jid], chat_row)
                    .optional()?
                    .map(|row| with_latest(conn, row))
                    .transpose()
            })
            .await
    }

    /// Chats, most recently active first. Communities themselves aren't chats.
    pub(crate) async fn chats(&self, limit: usize) -> Result<Vec<ChatRow>, CoreError> {
        let limit = i64::try_from(limit).unwrap_or(i64::MAX);
        self.db
            .call(move |conn| {
                let rows: Vec<ChatRow> = {
                    let mut stmt = conn.prepare(&format!(
                        "{CHAT_QUERY} WHERE c.jid NOT IN (SELECT jid FROM communities)
                         ORDER BY c.last_activity_ms IS NULL,
                                               c.last_activity_ms DESC LIMIT ?1"
                    ))?;
                    stmt.query_map([limit], chat_row)?
                        .collect::<rusqlite::Result<_>>()?
                };
                rows.into_iter().map(|row| with_latest(conn, row)).collect()
            })
            .await
    }

    /// Up to `limit` messages older than `before` (`(timestamp, rowid)`; `None`: the newest),
    /// oldest first, and whether older ones exist.
    pub(crate) async fn page(
        &self,
        chat: &str,
        before: Option<(i64, i64)>,
        limit: usize,
    ) -> Result<(Vec<MessageRow>, bool), CoreError> {
        let chat = chat.to_owned();
        let limit = i64::try_from(limit).unwrap_or(i64::MAX);
        self.db
            .call(move |conn| {
                let (ts, rowid) = before.unwrap_or((i64::MAX, i64::MAX));
                let mut stmt = conn.prepare(&format!(
                    "{MESSAGE_QUERY} WHERE m.chat = ?1
                       AND (m.timestamp_ms < ?2 OR (m.timestamp_ms = ?2 AND m.rowid < ?3))
                     ORDER BY m.timestamp_ms DESC, m.rowid DESC LIMIT ?4"
                ))?;
                let mut rows: Vec<MessageRow> = stmt
                    .query_map(params![chat, ts, rowid, limit + 1], message_row)?
                    .collect::<rusqlite::Result<_>>()?;
                let more = rows.len() > usize::try_from(limit).unwrap_or(usize::MAX);
                rows.truncate(usize::try_from(limit).unwrap_or(usize::MAX));
                rows.reverse();
                Ok((rows, more))
            })
            .await
    }

    /// All messages of the chat at or after `from` (timestamp, rowid), oldest first.
    pub(crate) async fn since(
        &self,
        chat: &str,
        from: (i64, i64),
    ) -> Result<Vec<MessageRow>, CoreError> {
        let chat = chat.to_owned();
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare(&format!(
                    "{MESSAGE_QUERY} WHERE m.chat = ?1
                       AND (m.timestamp_ms > ?2 OR (m.timestamp_ms = ?2 AND m.rowid >= ?3))
                     ORDER BY m.timestamp_ms, m.rowid"
                ))?;
                stmt.query_map(params![chat, from.0, from.1], message_row)?
                    .collect()
            })
            .await
    }

    /// Messages whose text (or caption, or poll question) matches `query`, newest first.
    pub(crate) async fn search(&self, query: MessageQuery) -> Result<Vec<FoundMessage>, CoreError> {
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(&format!(
                    "SELECT m.chat, m.id, m.sender,
                            COALESCE(k.full_name, m.sender_name, k.push_name),
                            (SELECT i.wire FROM identities i
                             WHERE i.id = m.sender AND i.wire LIKE '%@s.whatsapp.net' LIMIT 1),
                            m.from_me, m.timestamp_ms, {}
                     FROM messages_fts
                     JOIN messages m ON m.rowid = messages_fts.rowid
                     LEFT JOIN contacts k ON k.jid = m.sender
                     WHERE messages_fts MATCH ?1 AND m.timestamp_ms < ?2
                       AND (?4 IS NULL OR m.chat = ?4)
                     ORDER BY m.timestamp_ms DESC, m.rowid DESC LIMIT ?3",
                    search::snippet_sql("messages_fts")
                ))?;
                stmt.query_map(
                    params![
                        query.expression,
                        query.before_ms.unwrap_or(i64::MAX),
                        query.limit,
                        query.chat_id
                    ],
                    |row| {
                        Ok(FoundMessage {
                            chat: row.get(0)?,
                            id: row.get(1)?,
                            sender: row.get(2)?,
                            sender_name: row.get(3)?,
                            sender_phone: row.get(4)?,
                            from_me: row.get(5)?,
                            timestamp_ms: row.get(6)?,
                            snippet: search::snippet_spans(&row.get::<_, String>(7)?),
                        })
                    },
                )?
                .collect()
            })
            .await
    }

    /// Sets a chat's pinned and/or archived flag (from the phone, or our own change).
    /// The oldest stored message of `chat`: (wire chat JID, id, from me, timestamp).
    pub(crate) async fn oldest(
        &self,
        chat: &str,
    ) -> Result<Option<(String, String, bool, i64)>, CoreError> {
        let chat = chat.to_owned();
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT wire_chat, id, from_me, timestamp_ms FROM messages WHERE chat = ?1
                     ORDER BY timestamp_ms, rowid LIMIT 1",
                    [chat],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()
            })
            .await
    }

    /// Mutes `chat` until `until_ms` (-1: until unmuted), or unmutes it (`None`).
    pub(crate) async fn set_muted(
        &self,
        chat: &str,
        until_ms: Option<i64>,
    ) -> Result<(), CoreError> {
        let chat = chat.to_owned();
        self.db
            .call(move |conn| match until_ms {
                Some(until) => conn.execute(
                    "INSERT OR REPLACE INTO mutes (chat, until_ms) VALUES (?1, ?2)",
                    params![chat, until],
                ),
                None => conn.execute("DELETE FROM mutes WHERE chat = ?1", [chat]),
            })
            .await
            .map(drop)
    }

    /// Whether `chat` is muted at `now_ms`.
    pub(crate) async fn is_muted(&self, chat: &str, now_ms: i64) -> Result<bool, CoreError> {
        let chat = chat.to_owned();
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT until_ms FROM mutes WHERE chat = ?1",
                    [chat],
                    |row| row.get::<_, i64>(0),
                )
                .optional()
            })
            .await
            .map(|until| until.is_some_and(|until| until == -1 || until > now_ms))
    }

    pub(crate) async fn set_chat_flags(
        &self,
        jid: &str,
        pinned: Option<bool>,
        archived: Option<bool>,
    ) -> Result<(), CoreError> {
        let jid_owned = jid.to_owned();
        let changed = self
            .db
            .call(move |conn| {
                conn.execute(
                    "UPDATE chats SET pinned = COALESCE(?2, pinned), archived = COALESCE(?3, archived)
                     WHERE jid = ?1
                       AND (pinned IS NOT COALESCE(?2, pinned)
                            OR archived IS NOT COALESCE(?3, archived))",
                    params![jid_owned, pinned, archived],
                )
            })
            .await?;
        if changed > 0 {
            self.changed(jid);
        }
        Ok(())
    }

    /// The phone number (digits) of a person known by `id` (a phone-number or LID identity).
    pub(crate) async fn phone_of(&self, id: &str) -> Result<Option<String>, CoreError> {
        let digits = |wire: &str| -> String {
            wire.split(['@', ':'])
                .next()
                .unwrap_or_default()
                .chars()
                .filter(char::is_ascii_digit)
                .collect()
        };
        if id.ends_with("@s.whatsapp.net") {
            return Ok(Some(digits(id)).filter(|d| !d.is_empty()));
        }
        let id = id.to_owned();
        let wire: Option<String> = self
            .db
            .call(move |conn| {
                conn.query_row(
                    "SELECT wire FROM identities WHERE id = ?1 AND wire LIKE '%@s.whatsapp.net' LIMIT 1",
                    [id],
                    |row| row.get(0),
                )
                .optional()
            })
            .await?;
        Ok(wire.map(|w| digits(&w)).filter(|d| !d.is_empty()))
    }

    /// Marks a chat as unread (or not).
    pub(crate) async fn set_marked_unread(&self, jid: &str, unread: bool) -> Result<(), CoreError> {
        let jid_owned = jid.to_owned();
        let changed = self
            .db
            .call(move |conn| {
                conn.execute(
                    "UPDATE chats SET marked_unread = ?2 WHERE jid = ?1 AND marked_unread IS NOT ?2",
                    params![jid_owned, unread],
                )
            })
            .await?;
        if changed > 0 {
            self.changed(jid);
        }
        Ok(())
    }

    /// The chat's pictures and videos, files or links, newest first (before `before_ms`).
    pub(crate) async fn gallery(
        &self,
        chat: &str,
        kind: crate::api::types::GalleryKind,
        before_ms: Option<i64>,
        limit: u32,
    ) -> Result<Vec<MessageRow>, CoreError> {
        use crate::api::types::GalleryKind;
        let condition = match kind {
            GalleryKind::Media => {
                "json_extract(m.body, '$.type') = 'media'
                 AND json_extract(m.body, '$.kind') IN ('image', 'video')"
            }
            GalleryKind::Files => {
                "json_extract(m.body, '$.type') = 'media'
                 AND json_extract(m.body, '$.kind') IN ('document', 'audio')"
            }
            GalleryKind::Links => {
                "json_extract(m.body, '$.type') = 'text'
                 AND (json_extract(m.body, '$.text') LIKE '%https://%'
                      OR json_extract(m.body, '$.text') LIKE '%http://%')"
            }
        };
        let chat = chat.to_owned();
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare(&format!(
                    "{MESSAGE_QUERY} WHERE m.chat = ?1 AND m.timestamp_ms < ?2 AND {condition}
                     ORDER BY m.timestamp_ms DESC, m.rowid DESC LIMIT ?3"
                ))?;
                stmt.query_map(
                    params![chat, before_ms.unwrap_or(i64::MAX), limit],
                    message_row,
                )?
                .collect::<rusqlite::Result<Vec<_>>>()
            })
            .await
    }

    /// Records the groups we're in (names, communities and which community each belongs to).
    pub(crate) async fn set_groups(&self, groups: Vec<GroupInfo>) -> Result<(), CoreError> {
        self.db
            .call(move |conn| {
                let tx = conn.transaction()?;
                tx.execute("DELETE FROM communities", [])?;
                for group in &groups {
                    if group.is_community {
                        tx.execute(
                            "INSERT INTO communities (jid, name, member_count) VALUES (?1, ?2, ?3)",
                            params![
                                group.jid,
                                Some(&group.name).filter(|n| !n.is_empty()),
                                group.member_count
                            ],
                        )?;
                    } else {
                        tx.execute(
                            "INSERT INTO chats (jid, name, is_group, parent) VALUES (?1, ?2, 1, ?3)
                             ON CONFLICT (jid) DO UPDATE SET
                                 name = COALESCE(excluded.name, chats.name),
                                 parent = excluded.parent",
                            params![
                                group.jid,
                                Some(&group.name).filter(|n| !n.is_empty()),
                                group.parent
                            ],
                        )?;
                    }
                }
                tx.commit()
            })
            .await?;
        self.changed("");
        Ok(())
    }

    /// Ids of people we only know by LID (no phone number yet), whose names can't be matched
    /// to the address book.
    pub(crate) async fn lid_only_ids(&self) -> Result<Vec<String>, CoreError> {
        self.db
            .call(|conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT DISTINCT i.id FROM identities i
                     WHERE i.id LIKE '%@lid'
                       AND NOT EXISTS (SELECT 1 FROM identities p
                                       WHERE p.id = i.id AND p.wire LIKE '%@s.whatsapp.net')",
                )?;
                stmt.query_map([], |r| r.get(0))?.collect()
            })
            .await
    }

    /// Records that each list of JID forms (phone number, LID) is one person, merging what is
    /// stored under them. Lists whose forms are already linked are skipped. Returns how many
    /// people gained a link.
    pub(crate) async fn link_identities(
        &self,
        people: Vec<Vec<String>>,
    ) -> Result<usize, CoreError> {
        let linked = self
            .db
            .call(move |conn| {
                let tx = conn.transaction()?;
                let mut linked = 0;
                {
                    let mut lookup =
                        tx.prepare_cached("SELECT id FROM identities WHERE wire = ?1")?;
                    for forms in &people {
                        let mut ids = Vec::with_capacity(forms.len());
                        for form in forms {
                            ids.push(
                                lookup
                                    .query_row([form], |r| r.get::<_, String>(0))
                                    .optional()?,
                            );
                        }
                        let first = ids.first().cloned().flatten();
                        if first.is_some() && ids.iter().all(|id| *id == first) {
                            continue;
                        }
                        resolve_tx(&tx, forms)?;
                        linked += 1;
                    }
                }
                tx.commit()?;
                Ok(linked)
            })
            .await?;
        if linked > 0 {
            // Chats and senders may have merged anywhere.
            self.changed("");
        }
        Ok(linked)
    }

    /// Records that `reader` read messages `ids` of `chat` (the first time counts).
    pub(crate) async fn add_read_receipts(
        &self,
        chat: &str,
        ids: Vec<String>,
        reader: String,
        timestamp_ms: i64,
    ) -> Result<(), CoreError> {
        let chat_owned = chat.to_owned();
        self.db
            .call(move |conn| {
                let tx = conn.transaction()?;
                {
                    let mut insert = tx.prepare_cached(
                        "INSERT OR IGNORE INTO receipts (chat, id, reader, timestamp_ms)
                         VALUES (?1, ?2, ?3, ?4)",
                    )?;
                    for id in &ids {
                        insert.execute(params![chat_owned, id, reader, timestamp_ms])?;
                    }
                }
                tx.commit()
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// Who read which of messages `ids` of `chat`.
    pub(crate) async fn read_receipts(
        &self,
        chat: &str,
        ids: Vec<String>,
    ) -> Result<Vec<ReceiptRow>, CoreError> {
        let chat = chat.to_owned();
        let ids = serde_json::to_string(&ids).map_err(|e| CoreError::storage(e.to_string()))?;
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT r.id, r.reader, COALESCE(k.full_name, k.push_name),
                            (SELECT i.wire FROM identities i
                             WHERE i.id = r.reader AND i.wire LIKE '%@s.whatsapp.net' LIMIT 1),
                            r.timestamp_ms
                     FROM receipts r LEFT JOIN contacts k ON k.jid = r.reader
                     WHERE r.chat = ?1 AND r.id IN (SELECT value FROM json_each(?2))",
                )?;
                stmt.query_map(params![chat, ids], |row| {
                    Ok(ReceiptRow {
                        id: row.get(0)?,
                        reader: row.get(1)?,
                        name: row.get(2)?,
                        phone: row.get(3)?,
                        timestamp_ms: row.get(4)?,
                    })
                })?
                .collect()
            })
            .await
    }

    /// The stored message (media reference) of `chat`'s message `id`.
    pub(crate) async fn media_blob(
        &self,
        chat: &str,
        id: &str,
    ) -> Result<Option<Vec<u8>>, CoreError> {
        let (chat, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT media FROM messages WHERE chat = ?1 AND id = ?2",
                    params![chat, id],
                    |row| row.get::<_, Option<Vec<u8>>>(0),
                )
                .optional()
                .map(Option::flatten)
            })
            .await
    }

    /// Sets `voter`'s choice in poll `poll` (an empty list takes the vote back).
    pub(crate) async fn set_poll_vote(
        &self,
        chat: &str,
        poll: &str,
        voter: &str,
        options: Vec<String>,
        timestamp_ms: i64,
    ) -> Result<(), CoreError> {
        let options =
            serde_json::to_string(&options).map_err(|e| CoreError::storage(e.to_string()))?;
        let (chat_owned, poll, voter) = (chat.to_owned(), poll.to_owned(), voter.to_owned());
        self.db
            .call(move |conn| {
                conn.execute(
                    "INSERT INTO poll_votes (chat, poll, voter, options, timestamp_ms)
                     VALUES (?1, ?2, ?3, ?4, ?5)
                     ON CONFLICT (chat, poll, voter) DO UPDATE
                     SET options = excluded.options, timestamp_ms = excluded.timestamp_ms
                     WHERE excluded.timestamp_ms >= poll_votes.timestamp_ms",
                    params![chat_owned, poll, voter, options, timestamp_ms],
                )
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// The votes in polls `polls` of `chat`: (poll, voter, answer names).
    pub(crate) async fn poll_votes(
        &self,
        chat: &str,
        polls: Vec<String>,
    ) -> Result<Vec<(String, String, Vec<String>)>, CoreError> {
        let chat = chat.to_owned();
        let polls = serde_json::to_string(&polls).map_err(|e| CoreError::storage(e.to_string()))?;
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT poll, voter, options FROM poll_votes
                     WHERE chat = ?1 AND poll IN (SELECT value FROM json_each(?2))",
                )?;
                stmt.query_map(params![chat, polls], |r| {
                    let options: String = r.get(2)?;
                    Ok((
                        r.get(0)?,
                        r.get(1)?,
                        serde_json::from_str(&options).unwrap_or_default(),
                    ))
                })?
                .collect()
            })
            .await
    }

    /// Pins or unpins a message.
    pub(crate) async fn set_pin(
        &self,
        chat: &str,
        id: &str,
        pinned: bool,
        timestamp_ms: i64,
    ) -> Result<(), CoreError> {
        let (chat_owned, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                if pinned {
                    conn.execute(
                        "INSERT OR REPLACE INTO pins (chat, id, timestamp_ms) VALUES (?1, ?2, ?3)",
                        params![chat_owned, id, timestamp_ms],
                    )
                } else {
                    conn.execute(
                        "DELETE FROM pins WHERE chat = ?1 AND id = ?2",
                        params![chat_owned, id],
                    )
                }
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// The pinned messages of `chat`, oldest pin first.
    pub(crate) async fn pins(&self, chat: &str) -> Result<Vec<String>, CoreError> {
        let chat = chat.to_owned();
        self.db
            .call(move |conn| {
                let mut stmt = conn
                    .prepare_cached("SELECT id FROM pins WHERE chat = ?1 ORDER BY timestamp_ms")?;
                stmt.query_map([chat], |r| r.get(0))?.collect()
            })
            .await
    }

    /// Earlier versions of message `id`: (body, when it was replaced).
    pub(crate) async fn edits(
        &self,
        chat: &str,
        id: &str,
    ) -> Result<Vec<(StoredBody, i64)>, CoreError> {
        let (chat, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT body, timestamp_ms FROM edits WHERE chat = ?1 AND id = ?2 ORDER BY rowid",
                )?;
                stmt.query_map(params![chat, id], |r| {
                    let body: String = r.get(0)?;
                    Ok((serde_json::from_str(&body).unwrap_or(StoredBody::Pending), r.get(1)?))
                })?
                .collect()
            })
            .await
    }

    /// The text body and time of message `id`.
    pub(crate) async fn message_body(
        &self,
        chat: &str,
        id: &str,
    ) -> Result<Option<(StoredBody, i64, String)>, CoreError> {
        let (chat, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT body, timestamp_ms, sender FROM messages WHERE chat = ?1 AND id = ?2",
                    params![chat, id],
                    |r| {
                        let body: String = r.get(0)?;
                        Ok((
                            serde_json::from_str(&body).unwrap_or(StoredBody::Pending),
                            r.get(1)?,
                            r.get(2)?,
                        ))
                    },
                )
                .optional()
            })
            .await
    }

    /// Removes a message (one that failed to send).
    pub(crate) async fn delete_message(&self, chat: &str, id: &str) -> Result<(), CoreError> {
        let (chat_owned, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.execute(
                    "DELETE FROM messages WHERE chat = ?1 AND id = ?2",
                    params![chat_owned, id],
                )
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// Names of people by the number part of their JID (for showing mentions).
    pub(crate) async fn names_by_number(
        &self,
        numbers: Vec<String>,
    ) -> Result<Vec<(String, String)>, CoreError> {
        let numbers =
            serde_json::to_string(&numbers).map_err(|e| CoreError::storage(e.to_string()))?;
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT substr(i.wire, 1, instr(i.wire, '@') - 1), COALESCE(k.full_name, k.push_name)
                     FROM identities i JOIN contacts k ON k.jid = i.id
                     WHERE substr(i.wire, 1, instr(i.wire, '@') - 1) IN (SELECT value FROM json_each(?1))
                       AND COALESCE(k.full_name, k.push_name) IS NOT NULL",
                )?;
                stmt.query_map([numbers], |r| Ok((r.get(0)?, r.get(1)?)))?.collect()
            })
            .await
    }

    /// Stores the media reference of a message we sent, once uploaded.
    pub(crate) async fn set_media(
        &self,
        chat: &str,
        id: &str,
        media: Vec<u8>,
    ) -> Result<(), CoreError> {
        let (chat_owned, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.execute(
                    "UPDATE messages SET media = ?3 WHERE chat = ?1 AND id = ?2",
                    params![chat_owned, id, media],
                )
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// Adds file details to a stored media message.
    pub(crate) async fn set_media_info(
        &self,
        chat: &str,
        id: &str,
        info: StoredMediaInfo,
    ) -> Result<(), CoreError> {
        let info = serde_json::to_string(&info).map_err(|e| CoreError::storage(e.to_string()))?;
        let (chat, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.execute(
                    "UPDATE messages SET body = json_set(body, '$.info', json(?3))
                     WHERE chat = ?1 AND id = ?2",
                    params![chat, id, info],
                )
            })
            .await
            .map(drop)
    }

    /// Adds the link preview to text message `id` (made after it was shown).
    pub(crate) async fn set_preview(
        &self,
        chat: &str,
        id: &str,
        preview: StoredLinkPreview,
    ) -> Result<(), CoreError> {
        let preview =
            serde_json::to_string(&preview).map_err(|e| CoreError::storage(e.to_string()))?;
        let (chat_owned, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.execute(
                    "UPDATE messages SET body = json_set(body, '$.preview', json(?3))
                     WHERE chat = ?1 AND id = ?2",
                    params![chat_owned, id, preview],
                )
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// Sets (or with `None` removes) `sender`'s reaction to message `target`.
    pub(crate) async fn set_reaction(
        &self,
        chat: &str,
        target: &str,
        sender: &str,
        emoji: Option<String>,
        timestamp_ms: i64,
    ) -> Result<(), CoreError> {
        let (chat_owned, target, sender) = (chat.to_owned(), target.to_owned(), sender.to_owned());
        self.db
            .call(move |conn| match emoji.filter(|e| !e.is_empty()) {
                Some(emoji) => conn.execute(
                    "INSERT INTO reactions (chat, target, sender, emoji, timestamp_ms)
                     VALUES (?1, ?2, ?3, ?4, ?5)
                     ON CONFLICT (chat, target, sender) DO UPDATE
                     SET emoji = excluded.emoji, timestamp_ms = excluded.timestamp_ms
                     WHERE excluded.timestamp_ms >= reactions.timestamp_ms",
                    params![chat_owned, target, sender, emoji, timestamp_ms],
                ),
                None => conn.execute(
                    "DELETE FROM reactions WHERE chat = ?1 AND target = ?2 AND sender = ?3",
                    params![chat_owned, target, sender],
                ),
            })
            .await?;
        self.changed(chat);
        Ok(())
    }

    /// The reactions to messages `ids` of `chat`, oldest first.
    pub(crate) async fn reactions(
        &self,
        chat: &str,
        ids: Vec<String>,
    ) -> Result<Vec<ReactionRow>, CoreError> {
        let chat = chat.to_owned();
        let ids = serde_json::to_string(&ids).map_err(|e| CoreError::storage(e.to_string()))?;
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT r.target, r.sender, COALESCE(k.full_name, k.push_name),
                            (SELECT i.wire FROM identities i
                             WHERE i.id = r.sender AND i.wire LIKE '%@s.whatsapp.net' LIMIT 1),
                            r.emoji
                     FROM reactions r LEFT JOIN contacts k ON k.jid = r.sender
                     WHERE r.chat = ?1 AND r.target IN (SELECT value FROM json_each(?2))
                     ORDER BY r.timestamp_ms",
                )?;
                stmt.query_map(params![chat, ids], |row| {
                    Ok(ReactionRow {
                        target: row.get(0)?,
                        sender: row.get(1)?,
                        name: row.get(2)?,
                        phone: row.get(3)?,
                        emoji: row.get(4)?,
                    })
                })?
                .collect()
            })
            .await
    }

    /// `sender`'s reaction to `target`, if any.
    pub(crate) async fn reaction_of(
        &self,
        chat: &str,
        target: &str,
        sender: &str,
    ) -> Result<Option<String>, CoreError> {
        let (chat, target, sender) = (chat.to_owned(), target.to_owned(), sender.to_owned());
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT emoji FROM reactions WHERE chat = ?1 AND target = ?2 AND sender = ?3",
                    params![chat, target, sender],
                    |row| row.get(0),
                )
                .optional()
            })
            .await
    }

    /// The address-book or push name of a person.
    pub(crate) async fn contact_name(&self, id: &str) -> Result<Option<String>, CoreError> {
        let id = id.to_owned();
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT COALESCE(full_name, push_name) FROM contacts WHERE jid = ?1",
                    [id],
                    |row| row.get(0),
                )
                .optional()
                .map(Option::flatten)
            })
            .await
    }

    /// Records one group we just joined or created.
    pub(crate) async fn add_group(
        &self,
        jid: &str,
        name: &str,
        parent: Option<&str>,
    ) -> Result<(), CoreError> {
        let (jid_owned, name, parent) = (
            jid.to_owned(),
            Some(name.to_owned()).filter(|n| !n.is_empty()),
            parent.map(ToOwned::to_owned),
        );
        self.db
            .call(move |conn| {
                conn.execute(
                    "INSERT INTO chats (jid, name, is_group, parent) VALUES (?1, ?2, 1, ?3)
                     ON CONFLICT (jid) DO UPDATE SET
                         name = COALESCE(excluded.name, chats.name),
                         parent = COALESCE(excluded.parent, chats.parent)",
                    params![jid_owned, name, parent],
                )
            })
            .await?;
        self.changed(jid);
        Ok(())
    }

    /// The groups of community `community` we know of: (jid, name).
    pub(crate) async fn groups_in(
        &self,
        community: &str,
    ) -> Result<Vec<(String, Option<String>)>, CoreError> {
        let community = community.to_owned();
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT jid, name FROM chats WHERE parent = ?1 ORDER BY lower(name)",
                )?;
                stmt.query_map([community], |r| Ok((r.get(0)?, r.get(1)?)))?
                    .collect()
            })
            .await
    }

    /// Communities we're in, with the groups of each that we're in.
    pub(crate) async fn communities(&self) -> Result<Vec<CommunityRow>, CoreError> {
        self.db
            .call(|conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT m.jid, m.name, m.member_count,
                            (SELECT json_group_array(c.jid) FROM chats c WHERE c.parent = m.jid)
                     FROM communities m ORDER BY lower(m.name), m.jid",
                )?;
                stmt.query_map([], |row| {
                    Ok(CommunityRow {
                        jid: row.get(0)?,
                        name: row.get(1)?,
                        member_count: row.get(2)?,
                        groups: serde_json::from_str(&row.get::<_, String>(3)?).unwrap_or_default(),
                    })
                })?
                .collect()
            })
            .await
    }

    /// Contacts whose name or number contains `query`.
    pub(crate) async fn search_contacts(
        &self,
        query: &str,
        limit: u32,
    ) -> Result<Vec<ContactRow>, CoreError> {
        let mut pattern = String::from("%");
        for c in query.trim().chars() {
            if matches!(c, '\\' | '%' | '_') {
                pattern.push('\\');
            }
            pattern.push(c);
        }
        pattern.push('%');
        self.db
            .call(move |conn| {
                let mut stmt = conn.prepare_cached(
                    "SELECT k.jid, COALESCE(k.full_name, k.push_name),
                            (SELECT i.wire FROM identities i
                             WHERE i.id = k.jid AND i.wire LIKE '%@s.whatsapp.net' LIMIT 1)
                     FROM contacts k
                     WHERE k.full_name LIKE ?1 ESCAPE '\\' OR k.push_name LIKE ?1 ESCAPE '\\'
                        OR k.jid LIKE ?1 ESCAPE '\\'
                     ORDER BY k.full_name IS NULL, COALESCE(k.full_name, k.push_name)
                     LIMIT ?2",
                )?;
                stmt.query_map(params![pattern, limit], |row| {
                    Ok(ContactRow {
                        jid: row.get(0)?,
                        name: row.get(1)?,
                        phone: row.get(2)?,
                    })
                })?
                .collect()
            })
            .await
    }

    /// The message `id` of `chat`, as a reply quotes it.
    pub(crate) async fn quoted(
        &self,
        chat: &str,
        id: &str,
    ) -> Result<Option<QuotedRow>, CoreError> {
        let (chat, id) = (chat.to_owned(), id.to_owned());
        self.db
            .call(move |conn| {
                conn.query_row(
                    "SELECT sender, wire_sender, from_me, body FROM messages
                     WHERE chat = ?1 AND id = ?2",
                    params![chat, id],
                    |row| {
                        Ok(QuotedRow {
                            sender: row.get(0)?,
                            wire_sender: row.get(1)?,
                            from_me: row.get(2)?,
                            body: parse_body(&row.get::<_, String>(3)?),
                        })
                    },
                )
                .optional()
            })
            .await
    }

    pub(crate) async fn meta(&self, key: &'static str) -> Result<Option<String>, CoreError> {
        self.db
            .call(move |conn| {
                conn.query_row("SELECT value FROM meta WHERE key = ?1", [key], |r| r.get(0))
                    .optional()
            })
            .await
    }

    pub(crate) async fn set_meta(&self, key: &'static str, value: String) -> Result<(), CoreError> {
        self.db
            .call(move |conn| {
                conn.execute(
                    "INSERT INTO meta (key, value) VALUES (?1, ?2)
                     ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                    params![key, value],
                )
            })
            .await
            .map(drop)
    }

    /// Deletes all chats, messages and contacts (relinking a different phone number).
    pub(crate) async fn clear(&self) -> Result<(), CoreError> {
        self.db
            .call(|conn| {
                conn.execute_batch(
                    "DELETE FROM messages; DELETE FROM chats; DELETE FROM contacts; DELETE FROM receipts;
                     DELETE FROM reactions; DELETE FROM poll_votes; DELETE FROM pins;
                     DELETE FROM edits;
                     DELETE FROM identities;",
                )
            })
            .await?;
        self.changed("");
        Ok(())
    }
}

const CHAT_QUERY: &str = "SELECT c.jid, COALESCE(c.name, k.full_name, k.push_name),
                                 (SELECT i.wire FROM identities i
                                  WHERE i.id = c.jid AND i.wire LIKE '%@s.whatsapp.net' LIMIT 1),
                                 c.is_group, c.last_activity_ms, c.unread_count, c.pinned,
                                 c.archived, c.marked_unread
                          FROM chats c LEFT JOIN contacts k ON k.jid = c.jid";

const MESSAGE_QUERY: &str = "SELECT m.rowid, m.id, m.sender,
                                    COALESCE(k.full_name, m.sender_name, k.push_name),
                                    (SELECT i.wire FROM identities i
                                     WHERE i.id = m.sender AND i.wire LIKE '%@s.whatsapp.net'
                                     LIMIT 1),
                                    m.from_me, m.timestamp_ms, m.body, m.edited, m.status, m.error,
                                    m.reply_to,
                                    (SELECT COALESCE(r.full_name, r.push_name) FROM contacts r
                                     WHERE r.jid = json_extract(m.reply_to, '$.sender'))
                             FROM messages m LEFT JOIN contacts k ON k.jid = m.sender";

/// See [`MessageStore::resolve`]. Returns the id and the ids merged into it.
fn resolve_tx(tx: &Transaction<'_>, forms: &[String]) -> rusqlite::Result<(String, Vec<String>)> {
    let mut found: Vec<String> = Vec::new();
    for form in forms {
        let id: Option<String> = tx
            .query_row("SELECT id FROM identities WHERE wire = ?1", [form], |r| {
                r.get(0)
            })
            .optional()?;
        if let Some(id) = id
            && !found.contains(&id)
        {
            found.push(id);
        }
    }
    let Some(id) = found.first().cloned().or_else(|| forms.first().cloned()) else {
        return Ok((String::new(), Vec::new()));
    };
    for form in forms {
        tx.execute(
            "INSERT INTO identities (wire, id) VALUES (?1, ?2)
             ON CONFLICT (wire) DO UPDATE SET id = excluded.id",
            params![form, id],
        )?;
    }
    let merged: Vec<String> = found.into_iter().skip(1).collect();
    for old in &merged {
        merge_identity(tx, old, &id)?;
    }
    Ok((id, merged))
}

/// Folds everything stored under identity `old` into `new`.
fn merge_identity(tx: &Transaction<'_>, old: &str, new: &str) -> rusqlite::Result<()> {
    tx.execute(
        "UPDATE identities SET id = ?2 WHERE id = ?1",
        params![old, new],
    )?;
    // Messages: duplicates (same message under both ids) are dropped.
    tx.execute(
        "UPDATE OR IGNORE messages SET chat = ?2 WHERE chat = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM messages WHERE chat = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE receipts SET chat = ?2 WHERE chat = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM receipts WHERE chat = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE receipts SET reader = ?2 WHERE reader = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM receipts WHERE reader = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE reactions SET chat = ?2 WHERE chat = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM reactions WHERE chat = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE reactions SET sender = ?2 WHERE sender = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM reactions WHERE sender = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE poll_votes SET chat = ?2 WHERE chat = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM poll_votes WHERE chat = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE poll_votes SET voter = ?2 WHERE voter = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM poll_votes WHERE voter = ?1", [old])?;
    tx.execute(
        "UPDATE OR IGNORE messages SET sender = ?2 WHERE sender = ?1",
        params![old, new],
    )?;
    tx.execute("DELETE FROM messages WHERE sender = ?1", [old])?;
    // The chat.
    tx.execute(
        "INSERT INTO chats (jid, name, is_group, last_activity_ms, unread_count)
         SELECT ?2, name, is_group, last_activity_ms, unread_count FROM chats WHERE jid = ?1
         ON CONFLICT (jid) DO UPDATE SET
             name = COALESCE(chats.name, excluded.name),
             last_activity_ms = MAX(COALESCE(chats.last_activity_ms, 0),
                                    COALESCE(excluded.last_activity_ms, 0)),
             unread_count = chats.unread_count + excluded.unread_count",
        params![old, new],
    )?;
    tx.execute("DELETE FROM chats WHERE jid = ?1", [old])?;
    // Names.
    let names: Option<(Option<String>, Option<String>)> = tx
        .query_row(
            "SELECT full_name, push_name FROM contacts WHERE jid = ?1",
            [old],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()?;
    tx.execute("DELETE FROM contacts WHERE jid = ?1", [old])?;
    if let Some((full_name, push_name)) = names {
        set_contact_tx(tx, new, full_name, push_name)?;
    }
    Ok(())
}

fn set_contact_tx(
    conn: &Connection,
    jid: &str,
    full_name: Option<String>,
    push_name: Option<String>,
) -> rusqlite::Result<bool> {
    let changed = conn.execute(
        "INSERT INTO contacts (jid, full_name, push_name) VALUES (?1, ?2, ?3)
         ON CONFLICT (jid) DO UPDATE SET
             full_name = COALESCE(excluded.full_name, contacts.full_name),
             push_name = COALESCE(excluded.push_name, contacts.push_name)
         WHERE contacts.full_name IS NOT COALESCE(excluded.full_name, contacts.full_name)
            OR contacts.push_name IS NOT COALESCE(excluded.push_name, contacts.push_name)",
        params![jid, full_name, push_name],
    )?;
    Ok(changed > 0)
}

fn insert_tx(
    tx: &Transaction<'_>,
    m: &NewMessage,
    receipt_pending: bool,
) -> rusqlite::Result<Inserted> {
    let body = serde_json::to_string(&m.body)
        .map_err(|e| rusqlite::Error::ToSqlConversionFailure(Box::new(e)))?;
    let reply_to = m
        .reply_to
        .as_ref()
        .map(serde_json::to_string)
        .transpose()
        .map_err(|e| rusqlite::Error::ToSqlConversionFailure(Box::new(e)))?;
    let existing: Option<String> = tx
        .query_row(
            "SELECT body FROM messages WHERE chat = ?1 AND sender = ?2 AND id = ?3",
            params![m.chat, m.sender, m.id],
            |r| r.get(0),
        )
        .optional()?;
    match existing {
        None => {
            tx.execute(
                "INSERT INTO messages
                     (chat, id, sender, sender_name, from_me, timestamp_ms, body, media, status,
                      wire_chat, wire_sender, receipt_pending, reply_to)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
                params![
                    m.chat,
                    m.id,
                    m.sender,
                    m.sender_name,
                    m.from_me,
                    m.timestamp_ms,
                    body,
                    m.media,
                    m.status as i64,
                    m.wire_chat,
                    m.wire_sender,
                    receipt_pending,
                    reply_to
                ],
            )?;
            Ok(Inserted::New)
        }
        Some(old) if m.body != StoredBody::Pending && parse_body(&old) == StoredBody::Pending => {
            tx.execute(
                "UPDATE messages SET body = ?4, media = ?5,
                     sender_name = COALESCE(?6, sender_name), reply_to = COALESCE(?7, reply_to)
                 WHERE chat = ?1 AND sender = ?2 AND id = ?3",
                params![
                    m.chat,
                    m.sender,
                    m.id,
                    body,
                    m.media,
                    m.sender_name,
                    reply_to
                ],
            )?;
            Ok(Inserted::Replaced)
        }
        Some(_) => Ok(Inserted::Duplicate),
    }
}

fn touch_chat(
    conn: &Connection,
    jid: &str,
    is_group: bool,
    timestamp_ms: i64,
) -> rusqlite::Result<()> {
    conn.execute(
        "INSERT INTO chats (jid, is_group, last_activity_ms) VALUES (?1, ?2, ?3)
         ON CONFLICT (jid) DO UPDATE SET
             last_activity_ms = MAX(COALESCE(chats.last_activity_ms, 0), excluded.last_activity_ms)",
        params![jid, is_group, timestamp_ms],
    )?;
    Ok(())
}

/// Sets the chat's unread count to zero and drops its pending read receipts. Returns whether the
/// count changed.
fn clear_unread(conn: &Connection, chat: &str) -> rusqlite::Result<bool> {
    conn.execute(
        "UPDATE messages SET receipt_pending = 0 WHERE chat = ?1 AND receipt_pending = 1",
        [chat],
    )?;
    let changed = conn.execute(
        "UPDATE chats SET unread_count = 0, marked_unread = 0
         WHERE jid = ?1 AND (unread_count > 0 OR marked_unread)",
        [chat],
    )?;
    Ok(changed > 0)
}

fn chat_row(row: &Row<'_>) -> rusqlite::Result<ChatRow> {
    Ok(ChatRow {
        jid: row.get(0)?,
        name: row.get(1)?,
        phone: row.get(2)?,
        is_group: row.get(3)?,
        last_activity_ms: row.get(4)?,
        unread_count: row.get(5)?,
        pinned: row.get(6)?,
        archived: row.get(7)?,
        marked_unread: row.get(8)?,
        latest: None,
    })
}

fn with_latest(conn: &Connection, mut chat: ChatRow) -> rusqlite::Result<ChatRow> {
    chat.latest = conn
        .query_row(
            &format!(
                "{MESSAGE_QUERY} WHERE m.chat = ?1 ORDER BY m.timestamp_ms DESC, m.rowid DESC LIMIT 1"
            ),
            [&chat.jid],
            message_row,
        )
        .optional()?;
    Ok(chat)
}

fn message_row(row: &Row<'_>) -> rusqlite::Result<MessageRow> {
    let body: String = row.get(7)?;
    Ok(MessageRow {
        rowid: row.get(0)?,
        id: row.get(1)?,
        sender: row.get(2)?,
        sender_name: row.get(3)?,
        sender_phone: row.get(4)?,
        from_me: row.get(5)?,
        timestamp_ms: row.get(6)?,
        body: parse_body(&body),
        edited: row.get(8)?,
        status: Status::from_i64(row.get(9)?),
        error: row.get(10)?,
        reply_to: row
            .get::<_, Option<String>>(11)?
            .and_then(|json| serde_json::from_str(&json).ok()),
        reply_sender_name: row.get(12)?,
    })
}

fn parse_body(json: &str) -> StoredBody {
    serde_json::from_str(json).unwrap_or(StoredBody::Unsupported {
        kind: "unreadable".to_owned(),
    })
}

fn to_json(body: &StoredBody) -> Result<String, CoreError> {
    serde_json::to_string(body).map_err(|e| CoreError::storage(e.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    const PN: &str = "15551234567@s.whatsapp.net";
    const LID: &str = "100000012345678@lid";

    fn message(chat: &str, id: &str, ts: i64, from_me: bool) -> NewMessage {
        NewMessage {
            chat: chat.into(),
            id: id.into(),
            sender: if from_me { "me" } else { chat }.into(),
            sender_name: Some("One".into()),
            from_me,
            timestamp_ms: ts,
            body: StoredBody::Text {
                text: id.into(),
                preview: None,
            },
            media: None,
            status: if from_me {
                Status::Sending
            } else {
                Status::Received
            },
            wire_chat: chat.into(),
            wire_sender: chat.into(),
            is_group: false,
            reply_to: None,
        }
    }

    async fn store(name: &str) -> MessageStore {
        let path =
            std::env::temp_dir().join(format!("estuary-wa-{name}-{}.db", std::process::id()));
        let _ = std::fs::remove_file(&path);
        MessageStore::open(path).await.unwrap()
    }

    #[tokio::test]
    async fn unread_receipts_paging_and_placeholders() {
        let store = store("basic").await;
        let mut changes = store.changes();
        assert_eq!(
            store
                .insert(message(PN, "a", 10, false), true)
                .await
                .unwrap(),
            Inserted::New
        );
        assert_eq!(
            store
                .insert(message(PN, "a", 10, false), true)
                .await
                .unwrap(),
            Inserted::Duplicate
        );
        let mut pending = message(PN, "b", 20, false);
        pending.body = StoredBody::Pending;
        assert_eq!(store.insert(pending, true).await.unwrap(), Inserted::New);
        assert_eq!(
            store
                .insert(message(PN, "b", 20, false), true)
                .await
                .unwrap(),
            Inserted::Replaced
        );
        assert_eq!(&*changes.recv().await.unwrap(), PN);

        let chats = store.chats(10).await.unwrap();
        assert_eq!(chats[0].unread_count, 2);
        assert_eq!(
            chats[0].latest.as_ref().unwrap().body,
            StoredBody::Text {
                text: "b".into(),
                preview: None
            }
        );

        store
            .set_contact(PN, Some("Uno".into()), None)
            .await
            .unwrap();
        assert_eq!(
            store.chats(10).await.unwrap()[0].name.as_deref(),
            Some("Uno")
        );

        assert_eq!(store.mark_read(PN).await.unwrap().len(), 2);
        assert!(store.mark_read(PN).await.unwrap().is_empty());
        assert_eq!(store.chats(10).await.unwrap()[0].unread_count, 0);

        store
            .insert(message(PN, "c", 30, true), false)
            .await
            .unwrap();
        let (newest, more) = store.page(PN, None, 2).await.unwrap();
        assert_eq!(
            newest.iter().map(|m| m.id.as_str()).collect::<Vec<_>>(),
            ["b", "c"]
        );
        assert!(more);
        let first = &newest[0];
        let (older, more) = store
            .page(PN, Some((first.timestamp_ms, first.rowid)), 5)
            .await
            .unwrap();
        assert_eq!(older.len(), 1);
        assert!(!more);

        store.set_status(PN, "c", Status::Read, None).await.unwrap();
        store
            .apply_receipt(PN, vec!["c".into()], Status::Delivered)
            .await
            .unwrap();
        let all = store.since(PN, (0, 0)).await.unwrap();
        assert_eq!(all.last().unwrap().status, Status::Read);

        assert!(store.edit(PN, "a", StoredBody::Revoked).await.unwrap());
        assert_eq!(
            store.since(PN, (0, 0)).await.unwrap()[0].body,
            StoredBody::Revoked
        );
    }

    #[tokio::test]
    async fn one_person_two_jids_is_one_chat() {
        let store = store("identities").await;
        // First seen by LID only, then by phone number only: two ids for now.
        let lid_id = store.resolve(vec![LID.into()]).await.unwrap();
        store
            .insert(message(&lid_id, "a", 10, false), true)
            .await
            .unwrap();
        let pn_id = store.resolve(vec![PN.into()]).await.unwrap();
        store
            .insert(message(&pn_id, "b", 20, false), true)
            .await
            .unwrap();
        store
            .set_contact(&lid_id, None, Some("Alice".into()))
            .await
            .unwrap();
        assert_eq!(store.chats(10).await.unwrap().len(), 2);

        // Learning that both are the same person merges them into one chat.
        let id = store.resolve(vec![PN.into(), LID.into()]).await.unwrap();
        assert_eq!(id, pn_id);
        let chats = store.chats(10).await.unwrap();
        assert_eq!(chats.len(), 1);
        assert_eq!(chats[0].jid, PN);
        assert_eq!(chats[0].unread_count, 2);
        assert_eq!(chats[0].name.as_deref(), Some("Alice"));
        assert_eq!(chats[0].phone.as_deref(), Some(PN));
        assert_eq!(store.since(PN, (0, 0)).await.unwrap().len(), 2);
        // Both forms now resolve to the same id.
        assert_eq!(store.resolve(vec![LID.into()]).await.unwrap(), PN);
    }

    fn query(text: &str) -> MessageQuery {
        MessageQuery {
            chat_id: None,
            expression: search::match_expression(text).unwrap(),
            before_ms: None,
            limit: 10,
        }
    }

    async fn found(store: &MessageStore, text: &str) -> Vec<String> {
        store
            .search(query(text))
            .await
            .unwrap()
            .into_iter()
            .map(|m| m.id)
            .collect()
    }

    #[tokio::test]
    async fn search_follows_edits_deletions_and_merges() {
        assert!(MIGRATIONS[0].contains(search::TOKENIZER));
        let path =
            std::env::temp_dir().join(format!("estuary-wa-search-{}.db", std::process::id()));
        let _ = std::fs::remove_file(&path);
        let store = MessageStore::open(path).await.unwrap();
        // Accents and case don't matter.
        let mut cafe = message(PN, "old", 5, false);
        cafe.body = StoredBody::Text {
            text: "Café olé".into(),
            preview: None,
        };
        store.insert(cafe, true).await.unwrap();
        assert_eq!(found(&store, "cafe").await, ["old"]);

        let mut text = message(PN, "a", 10, false);
        text.body = StoredBody::Text {
            text: "See you at the station".into(),
            preview: None,
        };
        store.insert(text, true).await.unwrap();
        let mut photo = message(PN, "b", 20, false);
        photo.body = StoredBody::Media {
            kind: StoredMedia::Image,
            caption: Some("station photo".into()),
            info: None,
        };
        store.insert(photo, true).await.unwrap();

        let hits = store.search(query("STAT")).await.unwrap();
        assert_eq!(
            hits.iter().map(|m| m.id.as_str()).collect::<Vec<_>>(),
            ["b", "a"]
        );
        assert_eq!(hits[1].snippet.iter().filter(|s| s.highlighted).count(), 1);
        let older = store
            .search(MessageQuery {
                chat_id: None,
                before_ms: Some(20),
                ..query("station")
            })
            .await
            .unwrap();
        assert_eq!(older.len(), 1);

        assert!(
            store
                .edit(
                    PN,
                    "a",
                    StoredBody::Text {
                        text: "at the airport".into(),
                        preview: None,
                    }
                )
                .await
                .unwrap()
        );
        assert_eq!(found(&store, "station").await, ["b"]);
        assert_eq!(found(&store, "airport").await, ["a"]);
        assert!(store.edit(PN, "b", StoredBody::Revoked).await.unwrap());
        assert!(found(&store, "station").await.is_empty());

        // Messages stay findable when two identities of a person merge.
        assert_eq!(store.resolve(vec![PN.into()]).await.unwrap(), PN);
        let lid_id = store.resolve(vec![LID.into()]).await.unwrap();
        let mut lid_message = message(&lid_id, "c", 30, false);
        lid_message.body = StoredBody::Text {
            text: "airport pickup".into(),
            preview: None,
        };
        store.insert(lid_message, true).await.unwrap();
        store.resolve(vec![PN.into(), LID.into()]).await.unwrap();
        let hits = store.search(query("airport")).await.unwrap();
        assert_eq!(
            hits.iter()
                .map(|m| (m.chat.as_str(), m.id.as_str()))
                .collect::<Vec<_>>(),
            [(PN, "c"), (PN, "a")]
        );

        store.clear().await.unwrap();
        assert!(found(&store, "airport").await.is_empty());
    }

    #[tokio::test]
    async fn linking_a_lid_to_a_number_brings_the_address_book_name() {
        let store = store("link").await;
        // A group message from someone known only by LID; their name is in the address book
        // under their phone number.
        let lid_id = store.resolve(vec![LID.into()]).await.unwrap();
        let mut group_message = message("123@g.us", "g1", 10, false);
        group_message.sender = lid_id.clone();
        group_message.sender_name = None;
        group_message.is_group = true;
        store.insert(group_message, true).await.unwrap();
        let pn_id = store.resolve(vec![PN.into()]).await.unwrap();
        store
            .set_contact(&pn_id, Some("Alice".into()), None)
            .await
            .unwrap();
        assert_eq!(
            store.lid_only_ids().await.unwrap(),
            std::slice::from_ref(&lid_id)
        );
        let before = &store.since("123@g.us", (0, 0)).await.unwrap()[0];
        assert_eq!(before.sender_name, None);

        assert_eq!(
            store
                .link_identities(vec![vec![PN.into(), LID.into()]])
                .await
                .unwrap(),
            1
        );
        let after = &store.since("123@g.us", (0, 0)).await.unwrap()[0];
        assert_eq!(after.sender_name.as_deref(), Some("Alice"));
        assert!(store.lid_only_ids().await.unwrap().is_empty());
        // Linking again changes nothing.
        assert_eq!(
            store
                .link_identities(vec![vec![PN.into(), LID.into()]])
                .await
                .unwrap(),
            0
        );
    }
}
