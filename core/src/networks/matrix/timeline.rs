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
    events::room::message::{RoomMessageEventContent, RoomMessageEventContentWithoutRelation},
};
use matrix_sdk_ui::{
    eyeball_im::VectorDiff,
    timeline::{Timeline, TimelineDetails, TimelineItem},
};

use super::convert::{self, Names};
use crate::{api::types::TimelineDiff, error::CoreError, networks::NetworkTimeline, runtime};

/// The Markdown for `body` with mentions as matrix.to links, and the mentioned users.
fn with_mentions(
    body: &str,
    mentions: &[crate::api::types::Mention],
) -> (String, Option<matrix_sdk::ruma::events::Mentions>) {
    let mut markdown = body.to_owned();
    let mut users = Vec::new();
    for mention in mentions {
        let Ok(user) = matrix_sdk::ruma::OwnedUserId::try_from(mention.user_id.as_str()) else {
            continue;
        };
        let name = mention.text.trim_start_matches('@').replace(['[', ']'], "");
        markdown = markdown.replacen(
            &mention.text,
            &format!("[{name}](https://matrix.to/#/{user})"),
            1,
        );
        users.push(user);
    }
    let mentions =
        (!users.is_empty()).then(|| matrix_sdk::ruma::events::Mentions::with_user_ids(users));
    (markdown, mentions)
}

impl MatrixTimeline {
    /// The send handle of a message not sent yet.
    async fn local_echo(
        &self,
        local_id: &str,
    ) -> Result<Option<matrix_sdk::send_queue::SendHandle>, CoreError> {
        Ok(self.timeline.items().await.iter().find_map(|item| {
            item.as_event()
                .filter(|e| e.transaction_id().map(|t| t.as_str()) == Some(local_id))
                .and_then(|e| e.local_echo_send_handle())
        }))
    }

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

    async fn send_text(
        &self,
        body: String,
        mentions: Vec<crate::api::types::Mention>,
    ) -> Result<(), CoreError> {
        // Queued with a local echo; delivery failures show up as the item's send state.
        let (markdown, users) = with_mentions(&body, &mentions);
        let mut content = RoomMessageEventContent::text_markdown(markdown);
        content.mentions = users;
        self.timeline
            .send(content.into())
            .await
            .map(|_handle| ())
            .map_err(|e| CoreError::network(format!("cannot send message: {e}")))
    }

    async fn send_reply(
        &self,
        body: String,
        in_reply_to: &str,
        mentions: Vec<crate::api::types::Mention>,
    ) -> Result<(), CoreError> {
        let target = EventId::parse(in_reply_to)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        let (markdown, users) = with_mentions(&body, &mentions);
        let mut content = RoomMessageEventContentWithoutRelation::text_markdown(markdown);
        content.mentions = users;
        self.timeline
            .send_reply(content, target)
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
        match self.timeline.mark_as_read(self.reads.receipt_type()).await {
            Ok(_) => self.reads.sent(&room),
            Err(e) => tracing::debug!("read receipt not sent yet: {e}"),
        }
        Ok(())
    }

    async fn retry_send(&self, local_id: &str) -> Result<(), CoreError> {
        let handle = self
            .local_echo(local_id)
            .await?
            .ok_or_else(|| CoreError::not_found("that message"))?;
        handle
            .unwedge()
            .await
            .map_err(|e| CoreError::network(format!("cannot send it again: {e}")))
    }

    async fn discard_send(&self, local_id: &str) -> Result<(), CoreError> {
        let handle = self
            .local_echo(local_id)
            .await?
            .ok_or_else(|| CoreError::not_found("that message"))?;
        handle
            .abort()
            .await
            .map(drop)
            .map_err(|e| CoreError::storage(format!("cannot remove it: {e}")))
    }

    async fn pin(&self, event_id: &str, pinned: bool) -> Result<(), CoreError> {
        let id = EventId::parse(event_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        let room = self.timeline.room();
        let result = if pinned {
            room.pin_event(&id).await
        } else {
            room.unpin_event(&id).await
        };
        result
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot change the pins: {e}")))
    }

    async fn pinned(&self) -> Result<Vec<crate::api::types::PinnedMessage>, CoreError> {
        let room = self.timeline.room();
        let ids = room.pinned_event_ids().unwrap_or_default();
        let mut pinned = Vec::with_capacity(ids.len());
        for id in ids {
            let event = room.load_or_fetch_event(&id, None).await.ok();
            let parsed = event.as_ref().and_then(super::notify::message_of);
            let sender_name = match &parsed {
                Some(m) => match room.get_member_no_sync(&m.sender).await {
                    Ok(Some(member)) => member.display_name().map(ToOwned::to_owned),
                    _ => Some(m.sender.localpart().to_owned()),
                },
                None => None,
            };
            pinned.push(crate::api::types::PinnedMessage {
                event_id: id.to_string(),
                sender_name,
                timestamp_ms: parsed.as_ref().map(|m| m.timestamp_ms),
                body: parsed.map(|m| m.body),
            });
        }
        Ok(pinned)
    }

    async fn event_source(&self, event_id: &str) -> Result<String, CoreError> {
        let item = self.item(event_id).await?;
        let raw = item
            .original_json()
            .ok_or_else(|| CoreError::not_found("the source of that message"))?;
        let value: serde_json::Value = serde_json::from_str(raw.json().get())
            .map_err(|e| CoreError::storage(e.to_string()))?;
        let mut source = serde_json::to_string_pretty(&value).unwrap_or_default();
        if let Some(edit) = item.latest_edit_json()
            && let Ok(edit) = serde_json::from_str::<serde_json::Value>(edit.json().get())
        {
            source.push_str("\n\n// Latest edit\n");
            source.push_str(&serde_json::to_string_pretty(&edit).unwrap_or_default());
        }
        Ok(source)
    }

    async fn edit_history(
        &self,
        event_id: &str,
    ) -> Result<Vec<crate::api::types::EditVersion>, CoreError> {
        use matrix_sdk::{
            room::{IncludeRelations, RelationsOptions},
            ruma::{
                UInt,
                events::{
                    AnySyncMessageLikeEvent, AnySyncTimelineEvent, SyncMessageLikeEvent,
                    relation::RelationType, room::message::Relation,
                },
            },
        };
        let item = self.item(event_id).await?;
        let mut versions = Vec::new();
        // The first version.
        if let Some(raw) = item.original_json()
            && let Ok(AnySyncTimelineEvent::MessageLike(AnySyncMessageLikeEvent::RoomMessage(
                SyncMessageLikeEvent::Original(original),
            ))) = raw.deserialize()
        {
            versions.push(crate::api::types::EditVersion {
                body: convert::msgtype_body(&original.content.msgtype),
                timestamp_ms: convert::millis(original.origin_server_ts),
            });
        }
        let id = EventId::parse(event_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
        let options = RelationsOptions {
            include_relations: IncludeRelations::RelationsOfType(RelationType::Replacement),
            limit: Some(UInt::from(50u32)),
            ..Default::default()
        };
        let relations = self
            .timeline
            .room()
            .relations(id, options)
            .await
            .map_err(|e| CoreError::network(format!("cannot load the edits: {e}")))?;
        for event in relations.chunk {
            if let Ok(AnySyncTimelineEvent::MessageLike(AnySyncMessageLikeEvent::RoomMessage(
                SyncMessageLikeEvent::Original(edit),
            ))) = event.raw().deserialize()
                && let Some(Relation::Replacement(replacement)) = edit.content.relates_to
            {
                versions.push(crate::api::types::EditVersion {
                    body: convert::msgtype_body(&replacement.new_content.msgtype),
                    timestamp_ms: convert::millis(edit.origin_server_ts),
                });
            }
        }
        versions.sort_by_key(|v| v.timestamp_ms);
        Ok(versions)
    }

    async fn members(
        &self,
        query: &str,
        limit: usize,
    ) -> Result<Vec<crate::api::types::Member>, CoreError> {
        use matrix_sdk::RoomMemberships;
        let query = query.trim().trim_start_matches('@').to_lowercase();
        let members = self
            .timeline
            .room()
            .members(RoomMemberships::JOIN)
            .await
            .map_err(|e| CoreError::network(format!("cannot load the members: {e}")))?;
        Ok(members
            .iter()
            .filter(|m| Some(m.user_id()) != self.own.as_deref())
            .filter(|m| {
                query.is_empty()
                    || m.user_id().as_str().to_lowercase().contains(&query)
                    || m.display_name()
                        .is_some_and(|n| n.to_lowercase().contains(&query))
            })
            .take(limit)
            .map(|m| crate::api::types::Member {
                user_id: m.user_id().to_string(),
                name: m
                    .display_name()
                    .map_or_else(|| m.user_id().localpart().to_owned(), ToOwned::to_owned),
                avatar_url: m.avatar_url().map(ToString::to_string),
            })
            .collect())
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

    async fn image_packs(&self) -> Result<Vec<crate::api::types::ImagePack>, CoreError> {
        super::extras::image_packs(self.timeline.room()).await
    }

    async fn send_sticker(&self, image: crate::api::types::PackImage) -> Result<(), CoreError> {
        super::extras::send_sticker(&self.timeline, image).await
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

    async fn send_location(
        &self,
        latitude: f64,
        longitude: f64,
        description: Option<String>,
    ) -> Result<(), CoreError> {
        use matrix_sdk::ruma::events::room::message::{
            LocationMessageEventContent, MessageType, RoomMessageEventContent,
        };
        let geo_uri = format!("geo:{latitude},{longitude}");
        let body = description.unwrap_or_else(|| format!("Location was shared at {geo_uri}"));
        let content = RoomMessageEventContent::new(MessageType::Location(
            LocationMessageEventContent::new(body, geo_uri),
        ));
        self.timeline
            .send(content.into())
            .await
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot share the place: {e}")))
    }

    /// Matrix has no contact messages: the card goes as a `.vcf` file, which phones import.
    async fn send_contact(&self, name: String, vcard: String) -> Result<(), CoreError> {
        use matrix_sdk::{
            attachment::{AttachmentInfo, BaseFileInfo},
            ruma::UInt,
        };
        use matrix_sdk_ui::timeline::{AttachmentConfig, AttachmentSource};

        let bytes = vcard.into_bytes();
        let size = UInt::new(bytes.len() as u64);
        let safe: String = name
            .chars()
            .map(|c| {
                if c.is_alphanumeric() || c == ' ' || c == '-' {
                    c
                } else {
                    '_'
                }
            })
            .collect();
        let config = AttachmentConfig {
            info: Some(AttachmentInfo::File(BaseFileInfo { size })),
            ..Default::default()
        };
        let mime = "text/vcard"
            .parse::<mime::Mime>()
            .unwrap_or(mime::TEXT_PLAIN);
        self.timeline
            .send_attachment(
                AttachmentSource::Data {
                    bytes,
                    filename: format!("{}.vcf", safe.trim()),
                },
                mime,
                config,
            )
            .use_send_queue()
            .await
            .map_err(|e| CoreError::network(format!("cannot share the contact: {e}")))
    }

    async fn toggle_reaction(&self, event_id: &str, key: &str) -> Result<(), CoreError> {
        let item = self.item(event_id).await?;
        self.timeline
            .toggle_reaction(&item.identifier(), key)
            .await
            .map(drop)
            .map_err(|e| CoreError::network(format!("cannot react: {e}")))
    }

    async fn edit(
        &self,
        event_id: &str,
        body: String,
        mentions: Vec<crate::api::types::Mention>,
    ) -> Result<(), CoreError> {
        let item = self.item(event_id).await?;
        let (markdown, users) = with_mentions(&body, &mentions);
        let mut content = RoomMessageEventContentWithoutRelation::text_markdown(markdown);
        content.mentions = users;
        self.timeline
            .edit(
                &item.identifier(),
                matrix_sdk::room::edit::EditedContent::RoomMessage(content),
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
        if typing && !self.reads.sends_typing() {
            return Ok(());
        }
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
