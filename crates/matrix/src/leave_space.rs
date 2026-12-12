//! Leaving a space, optionally with the rooms in it (and in its sub-spaces) that the user is in.

use std::collections::HashSet;

use matrix_sdk::ruma::{OwnedRoomId, RoomId, room::RoomType};
use matrix_sdk_ui::spaces::Error as SpaceError;

use super::MatrixNetwork;
use estuary_base::{
    api::{
        matrix_account::SpaceLeaveRoom,
        types::{ChatRef, NetworkKind},
    },
    error::CoreError,
};

fn parse_space(space_id: &str) -> Result<OwnedRoomId, CoreError> {
    RoomId::parse(space_id)
        .map_err(|e| CoreError::invalid_argument(format!("bad space id {space_id}: {e}")))
}

fn leave_error(error: impl std::fmt::Display) -> CoreError {
    CoreError::network(format!("cannot leave: {error}"))
}

impl MatrixNetwork {
    /// The joined rooms and sub-spaces under space `space_id`, innermost first, to offer leaving
    /// with it.
    pub async fn space_leave_rooms(
        &self,
        space_id: &str,
    ) -> Result<Vec<SpaceLeaveRoom>, CoreError> {
        let space_id = parse_space(space_id)?;
        let handle = match self.space_service.leave_space(&space_id).await {
            Ok(handle) => handle,
            // Not in the spaces known yet (e.g. just joined): nothing to offer.
            Err(SpaceError::RoomNotFound(_)) => return Ok(Vec::new()),
            Err(e) => return Err(leave_error(e)),
        };
        // Everything left along with the space: a room whose spaces are all in here is in no
        // other space the user is in.
        let leaving: HashSet<&RoomId> = handle
            .rooms()
            .iter()
            .map(|room| &*room.space_room.room_id)
            .collect();
        let mut rooms = Vec::new();
        for room in handle.rooms() {
            let summary = &room.space_room;
            if summary.room_id == space_id {
                continue;
            }
            let parents = self
                .space_service
                .joined_parent_ids_of_child(&summary.room_id)
                .await;
            rooms.push(SpaceLeaveRoom {
                chat: ChatRef {
                    account_id: self.handle.id().to_string(),
                    network: NetworkKind::Matrix,
                    id: summary.room_id.to_string(),
                },
                name: summary.display_name.clone(),
                avatar_url: summary.avatar_url.as_ref().map(ToString::to_string),
                is_space: summary.room_type == Some(RoomType::Space),
                // The user's chat lists are spaces to the SDK, but not to the user.
                only_in_this_space: parents.iter().all(|parent| {
                    leaving.contains(&**parent) || self.lists.hides_id(&self.client, parent)
                }),
                is_last_admin: room.is_last_owner,
            });
        }
        Ok(rooms)
    }

    /// Leaves space `space_id` and, first, those of its rooms in `rooms` (room IDs).
    pub async fn leave_space(&self, space_id: &str, rooms: Vec<String>) -> Result<(), CoreError> {
        let space_id = parse_space(space_id)?;
        let handle = match self.space_service.leave_space(&space_id).await {
            Ok(handle) => handle,
            Err(SpaceError::RoomNotFound(_)) => {
                return self
                    .room(space_id.as_str())?
                    .leave()
                    .await
                    .map_err(leave_error);
            }
            Err(e) => return Err(leave_error(e)),
        };
        let chosen: HashSet<String> = rooms.into_iter().collect();
        // The handle lists the space after everything in it, so rooms go first.
        handle
            .leave(|room| {
                room.space_room.room_id == space_id
                    || chosen.contains(room.space_room.room_id.as_str())
            })
            .await
            .map_err(leave_error)
    }
}
