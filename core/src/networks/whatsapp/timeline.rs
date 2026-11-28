//! A WhatsApp chat timeline, read from our message store.
//!
//! The timeline shows a window of the newest messages that grows backwards with pagination. On
//! every store change for the chat the window is rebuilt and diffed against what the UI has.

use std::{
    collections::HashMap,
    sync::{Arc, Mutex, PoisonError, Weak},
};

use async_trait::async_trait;
use chrono::{Local, TimeZone};
use futures_util::{StreamExt, stream::BoxStream};
use tokio::sync::{broadcast::error::RecvError, mpsc, watch};
use whatsapp_rust::Jid;

use super::{
    WhatsAppNetwork,
    convert::message_body,
    messages::{MessageRow, MessageStore, ReceiptRow, Status, StoredBody},
    person_label,
};
use crate::{
    api::types::{
        EventContent, ReadReceipt, ReplyPreview, SendState, TimelineDiff, TimelineEvent,
        TimelineItem, TimelineItemContent,
    },
    error::CoreError,
    networks::{NetworkTimeline, diff::diff_items},
    runtime,
};

/// Messages shown when a chat opens.
const INITIAL_MESSAGES: usize = 50;

pub(crate) struct WhatsAppTimeline {
    network: Weak<WhatsAppNetwork>,
    store: MessageStore,
    chat: String,
    is_group: bool,
    window: Arc<Mutex<Window>>,
    /// Bumped when the window grows, so subscribers rebuild.
    reload: watch::Sender<u64>,
}

/// The oldest message shown, `(timestamp, rowid)`, or `None` before anything is loaded.
#[derive(Default)]
struct Window {
    start: Option<(i64, i64)>,
    reached_start: bool,
}

impl WhatsAppTimeline {
    pub(crate) async fn open(
        network: Weak<WhatsAppNetwork>,
        store: MessageStore,
        chat: &str,
    ) -> Result<Arc<Self>, CoreError> {
        let is_group = chat
            .parse::<Jid>()
            .map(|jid| whatsapp_rust::wacore_binary::JidExt::is_group(&jid))
            .unwrap_or(false);
        Ok(Arc::new(Self {
            network,
            store,
            chat: chat.to_owned(),
            is_group,
            window: Arc::default(),
            reload: watch::channel(0).0,
        }))
    }

    fn network(&self) -> Result<Arc<WhatsAppNetwork>, CoreError> {
        self.network
            .upgrade()
            .ok_or_else(|| CoreError::not_signed_in("this WhatsApp account was removed"))
    }
}

/// Loads the window's messages; loads the newest page first if nothing is loaded yet.
async fn load(
    store: &MessageStore,
    chat: &str,
    window: &Mutex<Window>,
) -> Result<Vec<MessageRow>, CoreError> {
    let start = window.lock().unwrap_or_else(PoisonError::into_inner).start;
    match start {
        Some(start) => store.since(chat, start).await,
        None => {
            let (rows, more) = store.page(chat, None, INITIAL_MESSAGES).await?;
            let mut window = window.lock().unwrap_or_else(PoisonError::into_inner);
            window.start = rows.first().map(|row| (row.timestamp_ms, row.rowid));
            window.reached_start = !more;
            Ok(rows)
        }
    }
}

#[async_trait]
impl NetworkTimeline for WhatsAppTimeline {
    async fn subscribe(&self) -> BoxStream<'static, Vec<TimelineDiff>> {
        let (tx, rx) = mpsc::channel(16);
        let (store, chat, window, is_group) = (
            self.store.clone(),
            self.chat.clone(),
            self.window.clone(),
            self.is_group,
        );
        let mut reload = self.reload.subscribe();
        let task = runtime::spawn_guarded(async move {
            let mut changes = store.changes();
            let mut items: Vec<TimelineItem> = Vec::new();
            let mut first = true;
            loop {
                match load(&store, &chat, &window).await {
                    Ok(rows) => {
                        // Who read our messages, so the items can say "seen by".
                        let own_ids: Vec<String> = rows
                            .iter()
                            .filter(|r| r.from_me)
                            .map(|r| r.id.clone())
                            .collect();
                        let receipts = if own_ids.is_empty() {
                            Vec::new()
                        } else {
                            store
                                .read_receipts(&chat, own_ids)
                                .await
                                .unwrap_or_default()
                        };
                        let new_items = build_items(&rows, is_group, &receipts);
                        let diffs = if first {
                            vec![TimelineDiff::Reset {
                                items: new_items.clone(),
                            }]
                        } else {
                            diff_items(&items, &new_items)
                        };
                        first = false;
                        items = new_items;
                        if !diffs.is_empty() && tx.send(diffs).await.is_err() {
                            return;
                        }
                    }
                    Err(e) => tracing::warn!("cannot load WhatsApp messages: {e}"),
                }
                // Wait until this chat changes.
                loop {
                    tokio::select! {
                        change = changes.recv() => match change {
                            Ok(changed) if *changed == *chat => break,
                            Ok(_) => {}
                            Err(RecvError::Lagged(_)) => break,
                            Err(RecvError::Closed) => return,
                        },
                        changed = reload.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                    }
                }
            }
        });
        // The stream owns the task: dropping it (the UI closed the chat) stops the task.
        futures_util::stream::unfold((rx, task), |(mut rx, task)| async move {
            rx.recv().await.map(|diffs| (diffs, (rx, task)))
        })
        .boxed()
    }

    async fn paginate_backwards(&self, count: u16) -> Result<bool, CoreError> {
        let start = {
            let window = self.window.lock().unwrap_or_else(PoisonError::into_inner);
            if window.reached_start {
                return Ok(true);
            }
            window.start
        };
        let Some(start) = start else {
            return Ok(true);
        };
        let (rows, more) = self
            .store
            .page(&self.chat, Some(start), usize::from(count))
            .await?;
        {
            let mut window = self.window.lock().unwrap_or_else(PoisonError::into_inner);
            if let Some(first) = rows.first() {
                window.start = Some((first.timestamp_ms, first.rowid));
            }
            window.reached_start = !more;
        }
        self.reload.send_modify(|n| *n = n.wrapping_add(1));
        Ok(!more)
    }

    async fn send_text(&self, body: String) -> Result<(), CoreError> {
        self.network()?.send_text(&self.chat, body, None).await
    }

    async fn send_reply(&self, body: String, in_reply_to: &str) -> Result<(), CoreError> {
        self.network()?
            .send_text(&self.chat, body, Some(in_reply_to))
            .await
    }

    async fn mark_as_read(&self) -> Result<(), CoreError> {
        self.network()?.mark_read(&self.chat).await
    }
}

/// Timeline items for `rows` (oldest first): messages, with a date divider before each new day.
fn build_items(rows: &[MessageRow], is_group: bool, receipts: &[ReceiptRow]) -> Vec<TimelineItem> {
    // Each reader shows once, on the newest message they have read (like Matrix receipts).
    let mut newest: HashMap<&str, &ReceiptRow> = HashMap::new();
    let position: HashMap<&str, usize> = rows
        .iter()
        .enumerate()
        .map(|(i, r)| (r.id.as_str(), i))
        .collect();
    for receipt in receipts {
        let Some(&at) = position.get(receipt.id.as_str()) else {
            continue;
        };
        let entry = newest.entry(receipt.reader.as_str()).or_insert(receipt);
        if position
            .get(entry.id.as_str())
            .is_some_and(|&current| at > current)
        {
            *entry = receipt;
        }
    }
    let mut read_by: HashMap<&str, Vec<ReadReceipt>> = HashMap::new();
    for receipt in newest.values() {
        read_by
            .entry(receipt.id.as_str())
            .or_default()
            .push(ReadReceipt {
                user_id: receipt.reader.clone(),
                name: receipt
                    .name
                    .clone()
                    .or_else(|| Some(person_label(receipt.phone.as_deref(), &receipt.reader))),
                timestamp_ms: u64::try_from(receipt.timestamp_ms).ok(),
            });
    }
    for readers in read_by.values_mut() {
        readers.sort_by_key(|r| std::cmp::Reverse(r.timestamp_ms));
    }

    let mut items = Vec::with_capacity(rows.len() + 8);
    let mut current_day = None;
    for row in rows {
        let day = Local
            .timestamp_millis_opt(row.timestamp_ms)
            .single()
            .map(|time| time.date_naive());
        if day.is_some() && day != current_day {
            current_day = day;
            items.push(TimelineItem {
                id: format!("day:{}", day.map(|d| d.to_string()).unwrap_or_default()),
                content: TimelineItemContent::DateDivider {
                    timestamp_ms: millis(row.timestamp_ms),
                },
            });
        }
        items.push(TimelineItem {
            id: format!("wa:{}", row.id),
            content: TimelineItemContent::Event {
                event: event(
                    row,
                    is_group,
                    read_by.remove(row.id.as_str()).unwrap_or_default(),
                ),
            },
        });
    }
    items
}

fn event(row: &MessageRow, is_group: bool, read_by: Vec<ReadReceipt>) -> TimelineEvent {
    let sender_name = if row.from_me {
        None
    } else if is_group {
        Some(
            row.sender_name
                .clone()
                .unwrap_or_else(|| person_label(row.sender_phone.as_deref(), &row.sender)),
        )
    } else {
        row.sender_name.clone()
    };
    TimelineEvent {
        event_id: Some(row.id.clone()),
        sender_id: row.sender.clone(),
        sender_name,
        is_own: row.from_me,
        timestamp_ms: millis(row.timestamp_ms),
        content: EventContent::Message {
            body: message_body(&row.body),
        },
        is_edited: row.edited,
        send_state: match row.status {
            Status::Sending => SendState::Sending,
            Status::Failed => SendState::Failed {
                error: row.error.clone().unwrap_or_default(),
            },
            _ => SendState::Sent,
        },
        in_reply_to: row.reply_to.as_ref().map(|reply| ReplyPreview {
            event_id: reply.id.clone(),
            sender_id: reply.sender.clone(),
            sender_name: if reply.from_me {
                None
            } else {
                row.reply_sender_name.clone().or_else(|| {
                    reply
                        .sender
                        .as_deref()
                        .map(|sender| person_label(None, sender))
                })
            },
            is_own: reply.from_me,
            content: reply.body.as_ref().map(|body| EventContent::Message {
                body: message_body(body),
            }),
        }),
        can_reply: !matches!(row.status, Status::Sending | Status::Failed)
            && !matches!(row.body, StoredBody::Pending | StoredBody::Revoked),
        read_by,
    }
}

fn millis(ms: i64) -> u64 {
    u64::try_from(ms).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(id: &str, timestamp_ms: i64) -> MessageRow {
        MessageRow {
            rowid: 1,
            id: id.into(),
            sender: "15551234567@s.whatsapp.net".into(),
            sender_name: None,
            sender_phone: None,
            from_me: false,
            timestamp_ms,
            body: StoredBody::Text { text: id.into() },
            edited: false,
            status: Status::Received,
            error: None,
            reply_to: None,
            reply_sender_name: None,
        }
    }

    #[test]
    fn date_dividers_and_group_sender_names() {
        const DAY: i64 = 86_400_000;
        let rows = [
            row("a", 10 * DAY + 1000),
            row("b", 10 * DAY + 2000),
            row("c", 12 * DAY),
        ];
        let items = build_items(&rows, true, &[]);
        let kinds: Vec<_> = items
            .iter()
            .map(|i| match &i.content {
                TimelineItemContent::DateDivider { .. } => "day",
                _ => "msg",
            })
            .collect();
        // Days in local time: the first two messages may straddle midnight only if the test
        // machine's offset puts 1 s apart on two days, which no real offset does.
        assert_eq!(kinds, ["day", "msg", "msg", "day", "msg"]);
        let TimelineItemContent::Event { event } = &items[1].content else {
            panic!("expected a message");
        };
        assert_eq!(event.sender_name.as_deref(), Some("+15551234567"));
        assert_eq!(event.send_state, SendState::Sent);
    }
}
