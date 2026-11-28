//! A Matrix room timeline (matrix-sdk-ui) behind [`NetworkTimeline`].

use std::{
    collections::HashSet,
    sync::{Arc, Mutex, PoisonError},
};

use matrix_sdk::Room;

use async_trait::async_trait;
use futures_util::{StreamExt, future, stream, stream::BoxStream};
use matrix_sdk::ruma::{
    EventId, OwnedEventId, OwnedUserId,
    api::client::receipt::create_receipt::v3::ReceiptType,
    events::room::message::{RoomMessageEventContent, RoomMessageEventContentWithoutRelation},
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    timeline::{Timeline, TimelineDetails, TimelineItem},
};

use super::convert::{self, Names};
use crate::{api::types::TimelineDiff, error::CoreError, networks::NetworkTimeline, runtime};

impl MatrixTimeline {
    /// The timeline item of a (sent) event.
    async fn item(
        &self,
        event_id: &str,
    ) -> Result<matrix_sdk_ui::timeline::EventTimelineItem, CoreError> {
        let id = EventId::parse(event_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        self.timeline
            .item_by_event_id(&id)
            .await
            .ok_or_else(|| CoreError::not_found("that message"))
    }
}

pub(super) struct MatrixTimeline {
    timeline: Arc<Timeline>,
    own: Option<OwnedUserId>,
    /// Replies whose quoted event we already asked the server for.
    fetched: Arc<Mutex<HashSet<OwnedEventId>>>,
    /// Names of people with read receipts, looked up once.
    names: Arc<tokio::sync::Mutex<Names>>,
    reads: Arc<super::reads::Reads>,
}

/// Looks up the display names of people whose read receipts are on `items`.
async fn learn_names<'a>(
    room: &Room,
    names: &tokio::sync::Mutex<Names>,
    items: impl IntoIterator<Item = &'a Arc<TimelineItem>>,
) {
    let mut names = names.lock().await;
    for item in items {
        let Some(event) = item.as_event() else {
            continue;
        };
        let reactors = event
            .reactions()
            .values()
            .flat_map(|senders| senders.keys());
        for user in event.read_receipts().keys().chain(reactors) {
            if names.contains_key(user) {
                continue;
            }
            let name = match room.get_member_no_sync(user).await {
                Ok(Some(member)) => member.display_name().map(ToOwned::to_owned),
                _ => None,
            };
            names.insert(
                user.clone(),
                name.unwrap_or_else(|| user.localpart().to_owned()),
            );
        }
    }
}

impl MatrixTimeline {
    pub(super) fn new(
        timeline: Timeline,
        own: Option<OwnedUserId>,
        reads: Arc<super::reads::Reads>,
    ) -> Self {
        Self {
            timeline: Arc::new(timeline),
            own,
            reads,
            fetched: Arc::default(),
            names: Arc::default(),
        }
    }
}

/// Asks for the quoted event of replies whose quote isn't in the timeline; it arrives as a diff.
fn fetch_quotes<'a>(
    timeline: &Arc<Timeline>,
    fetched: &Mutex<HashSet<OwnedEventId>>,
    items: impl IntoIterator<Item = &'a Arc<TimelineItem>>,
) {
    for item in items {
        let Some(event) = item.as_event() else {
            continue;
        };
        let missing = event
            .content()
            .in_reply_to()
            .is_some_and(|reply| matches!(reply.event, TimelineDetails::Unavailable));
        let Some(id) = event.event_id().filter(|_| missing) else {
            continue;
        };
        if fetched
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .insert(id.to_owned())
        {
            let (timeline, id) = (timeline.clone(), id.to_owned());
            runtime::handle().spawn(async move {
                if let Err(e) = timeline.fetch_details_for_event(&id).await {
                    tracing::debug!("cannot load a quoted message: {e}");
                }
            });
        }
    }
}

fn diff_items(diff: &VectorDiff<Arc<TimelineItem>>) -> Vec<&Arc<TimelineItem>> {
    match diff {
        VectorDiff::Append { values } | VectorDiff::Reset { values } => values.iter().collect(),
        VectorDiff::PushFront { value }
        | VectorDiff::PushBack { value }
        | VectorDiff::Insert { value, .. }
        | VectorDiff::Set { value, .. } => vec![value],
        _ => Vec::new(),
    }
}

#[async_trait]
impl NetworkTimeline for MatrixTimeline {
    async fn subscribe(&self) -> BoxStream<'static, Vec<TimelineDiff>> {
        let (initial, updates) = self.timeline.subscribe().await;
        fetch_quotes(&self.timeline, &self.fetched, initial.iter());
        let room = self.timeline.room().clone();
        learn_names(&room, &self.names, initial.iter()).await;
        let own = self.own.clone();
        let reset = {
            let names = self.names.lock().await;
            TimelineDiff::Reset {
                items: initial
                    .iter()
                    .map(|item| convert::timeline_item(item, own.as_deref(), &names))
                    .collect(),
            }
        };
        let (timeline, fetched, names) = (
            self.timeline.clone(),
            self.fetched.clone(),
            self.names.clone(),
        );
        stream::once(future::ready(vec![reset]))
            .chain(updates.then(move |diffs| {
                let (timeline, fetched, names, room, own) = (
                    timeline.clone(),
                    fetched.clone(),
                    names.clone(),
                    room.clone(),
                    own.clone(),
                );
                async move {
                    for diff in &diffs {
                        fetch_quotes(&timeline, &fetched, diff_items(diff));
                    }
                    // Owned, so nothing borrowed through a fn item is held across the await.
                    let items: Vec<Arc<TimelineItem>> = diffs
                        .iter()
                        .flat_map(|diff| diff_items(diff).into_iter().cloned())
                        .collect();
                    learn_names(&room, &names, items.iter()).await;
                    let names = names.lock().await;
                    diffs
                        .into_iter()
                        .map(|diff| convert::timeline_diff(diff, own.as_deref(), &names))
                        .collect()
                }
            }))
            .boxed()
    }

    async fn paginate_backwards(&self, count: u16) -> Result<bool, CoreError> {
        self.timeline
            .paginate_backwards(count)
            .await
            .map_err(|e| CoreError::network(format!("cannot load older messages: {e}")))
    }

    async fn send_text(&self, body: String) -> Result<(), CoreError> {
        // Queued with a local echo; delivery failures show up as the item's send state.
        self.timeline
            .send(RoomMessageEventContent::text_markdown(body).into())
            .await
            .map(|_handle| ())
            .map_err(|e| CoreError::network(format!("cannot send message: {e}")))
    }

    async fn send_reply(&self, body: String, in_reply_to: &str) -> Result<(), CoreError> {
        let target = EventId::parse(in_reply_to)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        self.timeline
            .send_reply(
                RoomMessageEventContentWithoutRelation::text_markdown(body),
                target,
            )
            .await
            .map(|_handle| ())
            .map_err(|e| CoreError::network(format!("cannot send reply: {e}")))
    }

    async fn mark_as_read(&self) -> Result<(), CoreError> {
        // Read at once in the inbox; the receipt follows (and is retried if it can't go now).
        let room = self.timeline.room().room_id().to_owned();
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX));
        let latest = self
            .timeline
            .items()
            .await
            .iter()
            .rev()
            .find_map(|item| item.as_event().map(|e| convert::millis(e.timestamp())))
            .unwrap_or(0);
        self.reads.mark(
            room.clone(),
            now.max(latest),
            self.timeline.latest_event_id().await,
        );
        match self.timeline.mark_as_read(ReceiptType::Read).await {
            Ok(_) => self.reads.sent(&room),
            Err(e) => tracing::debug!("read receipt not sent yet: {e}"),
        }
        Ok(())
    }

    async fn vote(&self, poll_id: &str, answers: Vec<String>) -> Result<(), CoreError> {
        use matrix_sdk::ruma::events::poll::unstable_response::UnstablePollResponseEventContent;
        let id = EventId::parse(poll_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        self.timeline
            .send(UnstablePollResponseEventContent::new(answers, id).into())
            .await
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot vote: {e}")))
    }

    async fn end_poll(&self, poll_id: &str) -> Result<(), CoreError> {
        use matrix_sdk::ruma::events::poll::unstable_end::UnstablePollEndEventContent;
        let id = EventId::parse(poll_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        self.timeline
            .send(UnstablePollEndEventContent::new("The poll has ended", id).into())
            .await
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot end the poll: {e}")))
    }

    async fn send_poll(
        &self,
        question: String,
        answers: Vec<String>,
        max_selections: u32,
        disclosed: bool,
    ) -> Result<(), CoreError> {
        use matrix_sdk::ruma::{
            UInt,
            events::poll::{
                start::PollKind,
                unstable_start::{
                    NewUnstablePollStartEventContent, UnstablePollAnswer, UnstablePollAnswers,
                    UnstablePollStartContentBlock, UnstablePollStartEventContent,
                },
            },
        };
        // Plain text for clients without polls.
        let fallback = std::iter::once(question.clone())
            .chain(
                answers
                    .iter()
                    .enumerate()
                    .map(|(i, a)| format!("{}. {a}", i + 1)),
            )
            .collect::<Vec<_>>()
            .join("\n");
        let answers = UnstablePollAnswers::try_from(
            answers
                .iter()
                .enumerate()
                .map(|(i, a)| UnstablePollAnswer::new(format!("answer-{i}"), a))
                .collect::<Vec<_>>(),
        )
        .map_err(|_| CoreError::invalid_argument("a poll needs 2 to 20 answers"))?;
        let mut block = UnstablePollStartContentBlock::new(question, answers);
        block.kind = if disclosed {
            PollKind::Disclosed
        } else {
            PollKind::Undisclosed
        };
        block.max_selections = UInt::from(max_selections);
        let content = UnstablePollStartEventContent::New(
            NewUnstablePollStartEventContent::plain_text(fallback, block),
        );
        self.timeline
            .send(content.into())
            .await
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot send the poll: {e}")))
    }

    async fn send_media(&self, upload: crate::api::types::MediaUpload) -> Result<(), CoreError> {
        use matrix_sdk::{
            attachment::{
                AttachmentInfo, BaseAudioInfo, BaseFileInfo, BaseImageInfo, BaseVideoInfo,
                Thumbnail,
            },
            ruma::{UInt, events::room::message::TextMessageEventContent},
        };
        use matrix_sdk_ui::timeline::{AttachmentConfig, AttachmentSource};

        use crate::api::types::MediaKind;

        let read = |e: std::io::Error| CoreError::storage(format!("cannot read the file: {e}"));
        let bytes = tokio::fs::read(&upload.path).await.map_err(read)?;
        let size = UInt::try_from(bytes.len() as u64).ok();
        let uint = |v: Option<u32>| v.map(UInt::from);
        let duration = upload.duration_ms.map(std::time::Duration::from_millis);
        let info = match upload.kind {
            MediaKind::Image | MediaKind::Sticker => AttachmentInfo::Image(BaseImageInfo {
                height: uint(upload.height),
                width: uint(upload.width),
                size,
                ..Default::default()
            }),
            MediaKind::Video => AttachmentInfo::Video(BaseVideoInfo {
                duration,
                height: uint(upload.height),
                width: uint(upload.width),
                size,
                ..Default::default()
            }),
            MediaKind::Audio if upload.is_voice => AttachmentInfo::Voice(BaseAudioInfo {
                duration,
                size,
                waveform: Some(upload.waveform.clone()),
            }),
            MediaKind::Audio => AttachmentInfo::Audio(BaseAudioInfo {
                duration,
                size,
                waveform: None,
            }),
            MediaKind::File | MediaKind::Location => AttachmentInfo::File(BaseFileInfo { size }),
        };
        let thumbnail = match &upload.thumbnail_path {
            Some(path) => {
                let data = tokio::fs::read(path).await.map_err(read)?;
                Some(Thumbnail {
                    size: UInt::try_from(data.len() as u64).unwrap_or_default(),
                    data,
                    content_type: mime::IMAGE_JPEG,
                    height: UInt::from(upload.thumbnail_height.unwrap_or_default()),
                    width: UInt::from(upload.thumbnail_width.unwrap_or_default()),
                })
            }
            None => None,
        };
        let in_reply_to = match &upload.reply_to {
            Some(id) => Some(
                EventId::parse(id)
                    .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?,
            ),
            None => None,
        };
        let config = AttachmentConfig {
            info: Some(info),
            thumbnail,
            caption: upload
                .caption
                .filter(|c| !c.trim().is_empty())
                .map(TextMessageEventContent::markdown),
            in_reply_to,
            ..Default::default()
        };
        let mime = upload
            .mimetype
            .parse::<mime::Mime>()
            .unwrap_or(mime::APPLICATION_OCTET_STREAM);
        self.timeline
            .send_attachment(
                AttachmentSource::Data {
                    bytes,
                    filename: upload.filename,
                },
                mime,
                config,
            )
            .use_send_queue()
            .await
            .map_err(|e| CoreError::network(format!("cannot send the file: {e}")))
    }

    async fn toggle_reaction(&self, event_id: &str, key: &str) -> Result<(), CoreError> {
        let item = self.item(event_id).await?;
        self.timeline
            .toggle_reaction(&item.identifier(), key)
            .await
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot react: {e}")))
    }

    async fn edit(&self, event_id: &str, body: String) -> Result<(), CoreError> {
        let item = self.item(event_id).await?;
        self.timeline
            .edit(
                &item.identifier(),
                matrix_sdk::room::edit::EditedContent::RoomMessage(
                    RoomMessageEventContentWithoutRelation::text_markdown(body),
                ),
            )
            .await
            .map_err(|e| CoreError::network(format!("cannot edit the message: {e}")))
    }

    async fn delete(&self, event_id: &str) -> Result<(), CoreError> {
        let item = self.item(event_id).await?;
        self.timeline
            .redact(&item.identifier(), None)
            .await
            .map_err(|e| CoreError::network(format!("cannot delete the message: {e}")))
    }

    async fn set_typing(&self, typing: bool) -> Result<(), CoreError> {
        self.timeline
            .room()
            .typing_notice(typing)
            .await
            .map_err(|e| CoreError::network(format!("cannot send typing: {e}")))
    }

    fn typing(&self) -> BoxStream<'static, Vec<String>> {
        let room = self.timeline.room().clone();
        let own = self.own.clone();
        let (guard, rx) = room.subscribe_to_typing_notifications();
        stream::unfold((rx, guard, room), move |(mut rx, guard, room)| {
            let own = own.clone();
            async move {
                loop {
                    match rx.recv().await {
                        Ok(users) => {
                            let mut names = Vec::new();
                            for user in users.iter().filter(|u| Some(*u) != own.as_ref()) {
                                let name = match room.get_member_no_sync(user).await {
                                    Ok(Some(member)) => {
                                        member.display_name().map(ToOwned::to_owned)
                                    }
                                    _ => None,
                                };
                                names.push(name.unwrap_or_else(|| user.localpart().to_owned()));
                            }
                            return Some((names, (rx, guard, room)));
                        }
                        Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => {}
                        Err(tokio::sync::broadcast::error::RecvError::Closed) => return None,
                    }
                }
            }
        })
        .boxed()
    }
}
