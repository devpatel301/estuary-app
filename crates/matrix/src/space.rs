//! Browsing a Matrix space: its rooms and sub-spaces from the server's space hierarchy
//! (matrix-sdk-ui `SpaceRoomList`), including ones the user hasn't joined.

use std::sync::Arc;

use async_trait::async_trait;
use futures_util::{StreamExt, stream::BoxStream};
use matrix_sdk::{
    Client, RoomState,
    ruma::{OwnedRoomId, RoomId, RoomOrAliasId, room::RoomType},
};
use matrix_sdk_ui::{
    eyeball_im::Vector,
    spaces::{SpaceRoom, SpaceRoomList, SpaceService, room_list::SpaceRoomListPaginationState},
};
use tokio::sync::watch;

use super::{chat_summary, room_error};
use estuary_base::{
    api::types::{ChatRef, ChatSummary, Membership, NetworkKind, SpaceChild, SpaceChildren},
    error::CoreError,
    networks::NetworkSpaceView,
    runtime::{self, AbortOnDrop},
    util::watch_stream,
};

pub(super) struct MatrixSpaceView {
    client: Client,
    account_id: Arc<str>,
    list: Arc<SpaceRoomList>,
    children: watch::Receiver<SpaceChildren>,
    _mirror: AbortOnDrop<()>,
}

impl MatrixSpaceView {
    pub(super) async fn open(
        client: Client,
        service: &SpaceService,
        account_id: Arc<str>,
        space_id: OwnedRoomId,
    ) -> Arc<Self> {
        let list = Arc::new(service.space_room_list(space_id).await);
        let (tx, children) = watch::channel(SpaceChildren {
            children: Vec::new(),
            loading: true,
            complete: false,
        });
        let mirror = runtime::spawn_guarded(mirror(list.clone(), account_id.clone(), tx));
        // Nothing loads until asked; fetch the first page right away.
        let first = list.clone();
        runtime::handle().spawn(async move {
            if let Err(e) = first.paginate().await {
                tracing::warn!("cannot load the space's rooms: {e}");
            }
        });
        Arc::new(Self {
            client,
            account_id,
            list,
            children,
            _mirror: mirror,
        })
    }
}

#[async_trait]
impl NetworkSpaceView for MatrixSpaceView {
    fn subscribe(&self) -> BoxStream<'static, SpaceChildren> {
        watch_stream(self.children.clone())
    }

    async fn load_more(&self) -> Result<(), CoreError> {
        self.list
            .paginate()
            .await
            .map_err(|e| CoreError::network(format!("cannot load the space's rooms: {e}")))
    }

    async fn join(&self, chat_id: &str) -> Result<ChatSummary, CoreError> {
        let room_id = RoomId::parse(chat_id)
            .map_err(|e| CoreError::invalid_argument(format!("bad room id {chat_id}: {e}")))?;
        // The space lists which servers can get us in.
        let via = self
            .list
            .rooms()
            .await
            .into_iter()
            .find(|room| room.room_id == room_id)
            .map(|room| room.via)
            .unwrap_or_default();
        let room = self
            .client
            .join_room_by_id_or_alias(<&RoomOrAliasId>::from(&*room_id), &via)
            .await
            .map_err(|e| room_error("cannot join", e))?;
        let _ = room.display_name().await;
        Ok(chat_summary(&room, &self.account_id).await)
    }
}

async fn mirror(list: Arc<SpaceRoomList>, account_id: Arc<str>, tx: watch::Sender<SpaceChildren>) {
    let (initial, mut rooms) = list.subscribe_to_room_updates().await;
    let mut pagination = list.subscribe_to_pagination_state_updates();
    let mut items: Vector<SpaceRoom> = initial;
    loop {
        let state = list.pagination_state();
        tx.send_replace(SpaceChildren {
            children: items.iter().map(|room| child(&account_id, room)).collect(),
            loading: matches!(state, SpaceRoomListPaginationState::Loading),
            complete: matches!(
                state,
                SpaceRoomListPaginationState::Idle { end_reached: true }
            ),
        });
        tokio::select! {
            Some(diffs) = rooms.next() => {
                for diff in diffs {
                    diff.apply(&mut items);
                }
            }
            Some(_) = pagination.next() => {}
            else => return,
        }
    }
}

fn child(account_id: &Arc<str>, room: &SpaceRoom) -> SpaceChild {
    SpaceChild {
        chat: ChatRef {
            account_id: account_id.to_string(),
            network: NetworkKind::Matrix,
            id: room.room_id.to_string(),
        },
        name: room.display_name.clone(),
        topic: room.topic.clone().filter(|t| !t.is_empty()),
        avatar_url: room.avatar_url.as_ref().map(ToString::to_string),
        member_count: room.num_joined_members,
        is_space: room.room_type == Some(RoomType::Space),
        suggested: room.suggested,
        children_count: room.children_count,
        membership: match room.state {
            Some(RoomState::Joined) => Membership::Joined,
            Some(RoomState::Invited) => Membership::Invited,
            _ => Membership::NotJoined,
        },
    }
}
