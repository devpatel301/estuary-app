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

use crate::{error::CoreError, store::Database};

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
        unread_count INTEGER NOT NULL DEFAULT 0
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
        -- can be downloaded later (or re-requested once its URL expired). Milestone 6.
        media BLOB,
        -- Message ids are unique per chat and sender.
        UNIQUE (chat, sender, id)
    );
    CREATE INDEX messages_by_time ON messages (chat, timestamp_ms);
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
"];

/// Message content as stored. Kept independent of both the wire format and the UniFFI types.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub(crate) enum StoredBody {
    Text {
        text: String,
    },
    Media {
        kind: StoredMedia,
        caption: Option<String>,
    },
    Poll {
        question: String,
    },
    /// Couldn't be decrypted yet; WhatsApp retries, and the real message replaces this.
    Pending,
    /// Deleted for everyone.
    Revoked,
    Unsupported {
        kind: String,
    },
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
    pub(crate) latest: Option<MessageRow>,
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
                        "INSERT INTO chats (jid, name, is_group, last_activity_ms, unread_count)
                         VALUES (?1, ?2, ?3, ?4, ?5)
                         ON CONFLICT (jid) DO UPDATE SET
                             name = COALESCE(chats.name, excluded.name),
                             last_activity_ms = MAX(COALESCE(chats.last_activity_ms, 0),
                                                    COALESCE(excluded.last_activity_ms, 0)),
                             unread_count = MAX(chats.unread_count, excluded.unread_count)",
                        params![
                            jid,
                            chat.name.clone().filter(|_| chat.is_group),
                            chat.is_group,
                            chat.last_activity_ms,
                            chat.unread_count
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
                conn.execute(
                    "UPDATE messages SET body = ?3, edited = ?4, media = NULL
                     WHERE chat = ?1 AND id = ?2",
                    params![chat_owned, id, json, edited],
                )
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

    /// Group chats that have no name yet.
    pub(crate) async fn unnamed_groups(&self) -> Result<Vec<String>, CoreError> {
        self.db
            .call(|conn| {
                let mut stmt =
                    conn.prepare("SELECT jid FROM chats WHERE is_group = 1 AND name IS NULL")?;
                stmt.query_map([], |r| r.get(0))?.collect()
            })
            .await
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

    /// Chats, most recently active first.
    pub(crate) async fn chats(&self, limit: usize) -> Result<Vec<ChatRow>, CoreError> {
        let limit = i64::try_from(limit).unwrap_or(i64::MAX);
        self.db
            .call(move |conn| {
                let rows: Vec<ChatRow> = {
                    let mut stmt = conn.prepare(&format!(
                        "{CHAT_QUERY} ORDER BY c.last_activity_ms IS NULL,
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
                    "DELETE FROM messages; DELETE FROM chats; DELETE FROM contacts;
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
                                 c.is_group, c.last_activity_ms, c.unread_count
                          FROM chats c LEFT JOIN contacts k ON k.jid = c.jid";

const MESSAGE_QUERY: &str = "SELECT m.rowid, m.id, m.sender,
                                    COALESCE(k.full_name, m.sender_name, k.push_name),
                                    (SELECT i.wire FROM identities i
                                     WHERE i.id = m.sender AND i.wire LIKE '%@s.whatsapp.net'
                                     LIMIT 1),
                                    m.from_me, m.timestamp_ms, m.body, m.edited, m.status, m.error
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
                      wire_chat, wire_sender, receipt_pending)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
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
                    receipt_pending
                ],
            )?;
            Ok(Inserted::New)
        }
        Some(old) if m.body != StoredBody::Pending && parse_body(&old) == StoredBody::Pending => {
            tx.execute(
                "UPDATE messages SET body = ?4, media = ?5,
                     sender_name = COALESCE(?6, sender_name)
                 WHERE chat = ?1 AND sender = ?2 AND id = ?3",
                params![m.chat, m.sender, m.id, body, m.media, m.sender_name],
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
        "UPDATE chats SET unread_count = 0 WHERE jid = ?1 AND unread_count > 0",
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
            body: StoredBody::Text { text: id.into() },
            media: None,
            status: if from_me {
                Status::Sending
            } else {
                Status::Received
            },
            wire_chat: chat.into(),
            wire_sender: chat.into(),
            is_group: false,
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
            StoredBody::Text { text: "b".into() }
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
}
