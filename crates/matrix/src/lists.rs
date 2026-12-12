//! Chat lists on Matrix: private spaces that only the user is in, marked with a
//! `chat.estuary.list` state event. A chat is in a list when the list has an `m.space.child` event
//! for it with a non-empty `via`. Lists are kept out of everything that shows spaces (and chats).
//!
//! Sliding sync never brings the marker (the room list asks for a fixed set of state types), so
//! which spaces are lists is remembered here ([`ListMarks`], saved in the SDK store): learned when
//! a list is made here, or asked of the server once for each space the user created.

use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, Mutex, PoisonError},
    time::Duration,
};

use futures_util::StreamExt as _;
use matrix_sdk::{
    Client, Room, RoomState,
    deserialized_responses::RawAnySyncOrStrippedState,
    ruma::{
        RoomId,
        api::{
            client::{
                room::{
                    Visibility,
                    create_room::v3::{CreationContent, Request, RoomPreset},
                },
                state::get_state_event_for_key,
            },
            error::ErrorKind,
        },
        events::{AnyInitialStateEvent, StateEventType},
        room::RoomType,
        serde::Raw,
    },
};
use matrix_sdk_ui::spaces::SpaceService;
use serde_json::Value;
use tokio::sync::{broadcast, watch};
use tracing::{debug, warn};

use super::{MatrixNetwork, room_error};
use estuary_base::{
    api::types::{ChatList, ChatSummary},
    error::CoreError,
};

/// The state event (state key `""`, content `{}`) that makes a space a chat list.
const LIST_TYPE: &str = "chat.estuary.list";

/// Where [`ListMarks`] are saved in the SDK's store.
const MARKS_KEY: &[u8] = b"estuary.chat_list_marks";

/// How long a change waits for sync to bring it back, so lists read right after show it.
const SETTLE: Duration = Duration::from_secs(5);

/// Waits between checks of new spaces while the server can't be asked.
const MIN_RETRY: Duration = Duration::from_secs(5);
const MAX_RETRY: Duration = Duration::from_secs(300);

/// Which of the user's spaces are chat lists, as far as known.
pub(crate) struct ListMarks {
    /// Room ID → whether it's a list. Only spaces the user created are ever asked about.
    marks: Mutex<HashMap<String, bool>>,
    /// Held while saving, so saves land in order.
    saving: tokio::sync::Mutex<()>,
    /// Bumped when a mark changes.
    changed: watch::Sender<()>,
}

impl ListMarks {
    /// The marks saved in `client`'s store.
    pub(crate) async fn load(client: &Client) -> Arc<Self> {
        let marks = match client.state_store().get_custom_value(MARKS_KEY).await {
            Ok(Some(bytes)) => decode_marks(&bytes),
            Ok(None) => HashMap::new(),
            Err(e) => {
                warn!("cannot read which spaces are chat lists: {e}");
                HashMap::new()
            }
        };
        Arc::new(Self {
            marks: Mutex::new(marks),
            saving: tokio::sync::Mutex::new(()),
            changed: watch::channel(()).0,
        })
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, HashMap<String, bool>> {
        self.marks.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn known(&self, room_id: &RoomId) -> Option<bool> {
        self.lock().get(room_id.as_str()).copied()
    }

    /// Changes whenever a mark does.
    pub(crate) fn subscribe(&self) -> watch::Receiver<()> {
        self.changed.subscribe()
    }

    /// Whether `room` is kept out of spaces (and chats): a list, or a space the user created that
    /// hasn't been checked yet (so a list never shows as a space, even for a moment).
    pub(crate) fn hides(&self, room: &Room) -> bool {
        self.known(room.room_id())
            .unwrap_or_else(|| room.is_space() && created_by_user(room))
    }

    /// [`Self::hides`] for room `room_id`, if `client` knows it.
    pub(crate) fn hides_id(&self, client: &Client, room_id: &RoomId) -> bool {
        client.get_room(room_id).is_some_and(|room| self.hides(&room))
    }

    /// Takes the chats that are lists out of `chats`: one made here a moment ago that sync hasn't
    /// brought yet (until then the SDK doesn't know it's a space).
    pub(crate) fn drop_lists(&self, chats: &mut Vec<ChatSummary>) {
        let marks = self.lock();
        if marks.values().any(|is_list| *is_list) {
            chats.retain(|chat| marks.get(&chat.chat.id) != Some(&true));
        }
    }

    /// Whether `room` is a list, asking the server if it's a space the user created that hasn't
    /// been checked yet.
    pub(crate) async fn is_list(&self, client: &Client, room: &Room) -> bool {
        match self.known(room.room_id()) {
            Some(is_list) => is_list,
            None if room.is_space() && created_by_user(room) => {
                self.check(client, room).await.unwrap_or(false)
            }
            None => false,
        }
    }

    /// Whether `room` has the list marker: in the store if sync ever brought it, else asked of
    /// the server. `None` if the server can't say now. Remembers the answer.
    async fn check(&self, client: &Client, room: &Room) -> Option<bool> {
        let event_type = StateEventType::from(LIST_TYPE);
        let is_list = if let Ok(Some(_)) = room.get_state_event(event_type.clone(), "").await {
            true
        } else {
            let request = get_state_event_for_key::v3::Request::new(
                room.room_id().to_owned(),
                event_type,
                String::new(),
            );
            match client.send(request).await {
                Ok(_) => true,
                Err(e) if matches!(e.client_api_error_kind(), Some(ErrorKind::NotFound)) => false,
                Err(e) => {
                    debug!("cannot check whether a space is a chat list: {e}");
                    return None;
                }
            }
        };
        self.set(client, room.room_id(), Some(is_list)).await;
        Some(is_list)
    }

    /// Sets (`None`: forgets) whether `room_id` is a list, saving the marks if that changes them.
    pub(crate) async fn set(&self, client: &Client, room_id: &RoomId, is_list: Option<bool>) {
        let changed = {
            let mut marks = self.lock();
            let key = room_id.as_str();
            let before = match is_list {
                Some(is_list) => marks.insert(key.to_owned(), is_list),
                None => marks.remove(key),
            };
            before != is_list
        };
        if !changed {
            return;
        }
        {
            let _saving = self.saving.lock().await;
            let bytes = encode_marks(&self.lock());
            if let Err(e) = client.state_store().set_custom_value(MARKS_KEY, bytes).await {
                warn!("cannot save which spaces are chat lists: {e}");
            }
        }
        self.changed.send_replace(());
    }

    /// Checks each space the user created that isn't known yet, as they come (when the SDK's
    /// spaces change), retrying while the server can't be asked.
    pub(crate) async fn check_new_spaces(self: Arc<Self>, client: Client, spaces: Arc<SpaceService>) {
        let (_, mut updates) = spaces.subscribe_to_space_filters().await;
        let mut retry = MIN_RETRY;
        loop {
            let mut failed = false;
            for room in client.joined_space_rooms() {
                if self.known(room.room_id()).is_none()
                    && created_by_user(&room)
                    && self.check(&client, &room).await.is_none()
                {
                    failed = true;
                }
            }
            if failed {
                tokio::time::sleep(retry).await;
                retry = (retry * 2).min(MAX_RETRY);
                continue;
            }
            retry = MIN_RETRY;
            if updates.next().await.is_none() {
                return;
            }
        }
    }
}

/// Whether the user created `room` (lists are only ever spaces the user made).
fn created_by_user(room: &Room) -> bool {
    room.creators()
        .is_some_and(|creators| creators.iter().any(|user| user == room.own_user_id()))
}

fn decode_marks(bytes: &[u8]) -> HashMap<String, bool> {
    serde_json::from_slice::<HashMap<String, bool>>(bytes)
        .map(|marks| {
            marks
                .into_iter()
                .filter(|(id, _)| RoomId::parse(id).is_ok())
                .collect()
        })
        .unwrap_or_default()
}

fn encode_marks(marks: &HashMap<String, bool>) -> Vec<u8> {
    serde_json::to_vec(marks).unwrap_or_default()
}

/// The room a `m.space.child` state event (as JSON) puts in its space: its state key, when its
/// `via` lists a server. Without one (`{}`, as Element sends to take a room out), it puts none.
fn listed_child(event: &Value) -> Option<&str> {
    let via = event.get("content")?.get("via")?.as_array()?;
    if !via
        .iter()
        .any(|server| server.as_str().is_some_and(|s| !s.is_empty()))
    {
        return None;
    }
    event
        .get("state_key")?
        .as_str()
        .filter(|key| !key.is_empty())
}

/// The rooms `list`'s `m.space.child` events put in it, from the store.
async fn listed_ids(list: &Room) -> Vec<String> {
    let events = match list.get_state_events(StateEventType::SpaceChild).await {
        Ok(events) => events,
        Err(e) => {
            warn!("cannot read a chat list's chats: {e}");
            return Vec::new();
        }
    };
    events
        .into_iter()
        .filter_map(|raw| match raw {
            RawAnySyncOrStrippedState::Sync(raw) => raw.deserialize_as_unchecked::<Value>().ok(),
            RawAnySyncOrStrippedState::Stripped(_) => None,
        })
        .filter_map(|event| listed_child(&event).map(ToOwned::to_owned))
        .collect()
}

/// Whether `list`'s `m.space.child` event for `chat_id` (in the store) puts it in the list.
async fn is_listed(list: &Room, chat_id: &str) -> bool {
    match list.get_state_event(StateEventType::SpaceChild, chat_id).await {
        Ok(Some(RawAnySyncOrStrippedState::Sync(raw))) => raw
            .deserialize_as_unchecked::<Value>()
            .is_ok_and(|event| listed_child(&event).is_some()),
        _ => false,
    }
}

/// Waits until `done` (reading the store) holds, for [`SETTLE`] at most: the server has the
/// change, but the app reads lists again right after one and should see it.
async fn settle<T: Clone, F: Future<Output = bool>>(
    mut updates: broadcast::Receiver<T>,
    done: impl Fn() -> F,
) {
    let wait = async {
        loop {
            if done().await {
                return;
            }
            match updates.recv().await {
                Ok(_) | Err(broadcast::error::RecvError::Lagged(_)) => {}
                Err(broadcast::error::RecvError::Closed) => return,
            }
        }
    };
    if tokio::time::timeout(SETTLE, wait).await.is_err() {
        debug!("a chat list change hasn't come back from sync yet");
    }
}

/// Which of the SDK's space filters to show, given as (room ID, level) in its order (each
/// top-level space followed by the spaces under it): the index of each, and whether it's
/// top-level. Lists are left out; a space that's only under a list shows as top-level (once).
pub(crate) fn shown_spaces(entries: &[(&str, u8)], is_list: impl Fn(&str) -> bool) -> Vec<(usize, bool)> {
    // Top-level spaces and those under one that isn't a list.
    let mut placed = HashSet::new();
    let mut under_list = false;
    for &(id, level) in entries {
        if level == 0 {
            under_list = is_list(id);
        }
        if !under_list && !is_list(id) {
            placed.insert(id);
        }
    }
    let mut shown = Vec::new();
    let mut promoted = HashSet::new();
    under_list = false;
    for (index, &(id, level)) in entries.iter().enumerate() {
        if level == 0 {
            under_list = is_list(id);
        }
        if is_list(id) {
            continue;
        }
        if !under_list {
            shown.push((index, level == 0));
        } else if !placed.contains(id) && promoted.insert(id) {
            shown.push((index, true));
        }
    }
    shown
}

impl MatrixNetwork {
    /// Every joined space with the list marker, by name, with the joined rooms in it.
    pub(crate) async fn chat_lists_impl(&self) -> Result<Vec<ChatList>, CoreError> {
        let mut lists = Vec::new();
        for room in self.client.joined_rooms() {
            if !self.lists.is_list(&self.client, &room).await {
                continue;
            }
            let mut chat_ids: Vec<String> = listed_ids(&room)
                .await
                .into_iter()
                .filter(|id| {
                    RoomId::parse(id)
                        .ok()
                        .and_then(|id| self.client.get_room(&id))
                        .is_some_and(|chat| chat.state() == RoomState::Joined)
                })
                .collect();
            chat_ids.sort();
            chat_ids.dedup();
            let name = room
                .name()
                .filter(|name| !name.trim().is_empty())
                .or_else(|| room.cached_display_name().map(|name| name.to_string()))
                .unwrap_or_default();
            lists.push(ChatList {
                account_id: self.handle.id().to_string(),
                id: room.room_id().to_string(),
                name,
                chat_ids,
            });
        }
        lists.sort_by_cached_key(|list| (list.name.to_lowercase(), list.id.clone()));
        Ok(lists)
    }

    /// Makes a list: a private, unencrypted space with the marker, only the user in it.
    pub(crate) async fn create_chat_list_impl(&self, name: &str) -> Result<String, CoreError> {
        let mut creation = CreationContent::new();
        creation.room_type = Some(RoomType::Space);
        let marker = serde_json::json!({ "type": LIST_TYPE, "state_key": "", "content": {} });
        let mut request = Request::new();
        request.name = Some(name.trim().to_owned());
        request.preset = Some(RoomPreset::PrivateChat);
        request.visibility = Visibility::Private;
        request.creation_content =
            Some(Raw::new(&creation).map_err(|e| CoreError::invalid_argument(e.to_string()))?);
        request.initial_state = vec![
            Raw::new(&marker)
                .map_err(|e| CoreError::invalid_argument(e.to_string()))?
                .cast_unchecked::<AnyInitialStateEvent>(),
        ];
        let room = self
            .client
            .create_room(request)
            .await
            .map_err(|e| room_error("cannot make the list", e))?;
        self.lists.set(&self.client, room.room_id(), Some(true)).await;
        let updates = self.client.subscribe_to_room_updates(room.room_id());
        let room = &room;
        settle(updates, move || async move { room.is_space() }).await;
        Ok(room.room_id().to_string())
    }

    pub(crate) async fn rename_chat_list_impl(&self, list_id: &str, name: &str) -> Result<(), CoreError> {
        let room = self.list_room(list_id).await?;
        let name = name.trim();
        let updates = self.client.subscribe_to_room_updates(room.room_id());
        room.set_name(name.to_owned())
            .await
            .map_err(|e| room_error("cannot rename the list", e))?;
        let room = &room;
        settle(updates, move || async move { room.name().as_deref() == Some(name) }).await;
        Ok(())
    }

    /// Leaves and forgets the list's space; its chats stay.
    pub(crate) async fn delete_chat_list_impl(&self, list_id: &str) -> Result<(), CoreError> {
        let room = self.list_room(list_id).await?;
        room.leave()
            .await
            .map_err(|e| room_error("cannot delete the list", e))?;
        // Left is enough: only joined spaces are lists.
        if let Err(e) = room.forget().await {
            debug!("left a deleted chat list but cannot forget it: {e}");
        }
        self.lists.set(&self.client, room.room_id(), None).await;
        Ok(())
    }

    /// Puts a chat in a list (`m.space.child` with the user's server as `via`; room IDs may name
    /// no server) or takes it out (the same event, empty).
    pub(crate) async fn set_in_chat_list_impl(
        &self,
        list_id: &str,
        chat_id: &str,
        member: bool,
    ) -> Result<(), CoreError> {
        let list = self.list_room(list_id).await?;
        let chat = RoomId::parse(chat_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad room id {chat_id}: {e}")))?;
        if member && self.client.get_room(&chat).is_some_and(|room| room.is_space()) {
            return Err(CoreError::invalid_argument("a space can't go in a chat list"));
        }
        let content = if member {
            let server = self
                .client
                .user_id()
                .map(|user| user.server_name().to_string())
                .ok_or_else(|| CoreError::not_found("the account's server"))?;
            serde_json::json!({ "via": [server] })
        } else {
            serde_json::json!({})
        };
        let updates = self.client.subscribe_to_room_updates(list.room_id());
        list.send_state_event_raw("m.space.child", chat.as_str(), content)
            .await
            .map_err(|e| room_error("cannot change the list", e))?;
        let (list, chat) = (&list, chat.as_str());
        settle(updates, move || async move { is_listed(list, chat).await == member }).await;
        Ok(())
    }

    /// The joined list `list_id`.
    async fn list_room(&self, list_id: &str) -> Result<Room, CoreError> {
        let room = self.room(list_id)?;
        if room.state() != RoomState::Joined || !self.lists.is_list(&self.client, &room).await {
            return Err(CoreError::not_found("that list"));
        }
        Ok(room)
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn a_child_event_lists_a_room_only_with_a_server_to_join_through() {
        let event = |content: Value| json!({ "type": "m.space.child", "state_key": "!a:x.org", "content": content });
        assert_eq!(listed_child(&event(json!({ "via": ["x.org"] }))), Some("!a:x.org"));
        assert_eq!(
            listed_child(&event(json!({ "via": ["x.org"], "suggested": true }))),
            Some("!a:x.org")
        );
        // Taken out (Element), redacted, or never a valid child.
        assert_eq!(listed_child(&event(json!({}))), None);
        assert_eq!(listed_child(&event(json!({ "via": [] }))), None);
        assert_eq!(listed_child(&event(json!({ "via": [""] }))), None);
        assert_eq!(listed_child(&event(json!({ "via": "x.org" }))), None);
        assert_eq!(listed_child(&event(json!({ "via": [1] }))), None);
        assert_eq!(listed_child(&json!({ "content": { "via": ["x.org"] } })), None);
        assert_eq!(
            listed_child(&json!({ "state_key": "", "content": { "via": ["x.org"] } })),
            None
        );
    }

    #[test]
    fn marks_survive_saving_and_bad_ones_are_dropped() {
        let mut marks = HashMap::new();
        marks.insert("!list:x.org".to_owned(), true);
        marks.insert("!space:x.org".to_owned(), false);
        assert_eq!(decode_marks(&encode_marks(&marks)), marks);
        let decoded = decode_marks(br#"{"!ok:x.org": true, "not a room": true}"#);
        assert_eq!(decoded.len(), 1);
        assert_eq!(decoded.get("!ok:x.org"), Some(&true));
        assert!(decode_marks(b"garbage").is_empty());
    }

    #[test]
    fn lists_are_left_out_of_spaces() {
        let lists = ["!list", "!list2"];
        let is_list = |id: &str| lists.contains(&id);
        let entries = [
            ("!top", 0),
            ("!sub", 1),
            ("!list", 0),
            // Only under a list: shown as top-level.
            ("!lonely", 1),
            // Also under `!top`: stays there.
            ("!sub", 1),
            ("!other", 0),
            ("!list2", 1),
            ("!sub2", 1),
            ("!list2", 0),
            ("!lonely", 1),
        ];
        let shown: Vec<(&str, bool)> = shown_spaces(&entries, is_list)
            .into_iter()
            .map(|(index, top)| (entries[index].0, top))
            .collect();
        assert_eq!(
            shown,
            [
                ("!top", true),
                ("!sub", false),
                ("!lonely", true),
                ("!other", true),
                ("!sub2", false),
            ]
        );
        assert!(shown_spaces(&[], is_list).is_empty());
    }
}
