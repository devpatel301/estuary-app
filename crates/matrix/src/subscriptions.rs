//! Sliding sync room subscriptions for the rooms open on screen.
//!
//! The room list syncs only a little of each room's state. A subscribed room also gets the rest
//! of what a chat screen shows, notably its list of pinned messages (`m.room.pinned_events`),
//! which the room list never asks for.

use std::{
    collections::HashMap,
    sync::{Arc, Mutex, MutexGuard, PoisonError, Weak},
};

use matrix_sdk::ruma::{OwnedRoomId, RoomId};
use matrix_sdk_ui::room_list_service::RoomListService;

use estuary_base::runtime;

pub(super) struct RoomSubscriptions {
    service: Arc<RoomListService>,
    /// Open rooms, with how many timelines each has open.
    open: Mutex<HashMap<OwnedRoomId, usize>>,
    /// Held while handing the open rooms to the room list service, so the last set it gets is
    /// the current one.
    sending: tokio::sync::Mutex<()>,
}

impl RoomSubscriptions {
    pub(super) fn new(service: Arc<RoomListService>) -> Arc<Self> {
        Arc::new(Self {
            service,
            open: Mutex::default(),
            sending: tokio::sync::Mutex::default(),
        })
    }

    /// Keeps `room` subscribed until the returned guard is dropped.
    pub(super) fn hold(self: &Arc<Self>, room: &RoomId) -> RoomSubscription {
        *self.open().entry(room.to_owned()).or_default() += 1;
        self.send();
        RoomSubscription {
            subscriptions: Arc::downgrade(self),
            room: room.to_owned(),
        }
    }

    fn open(&self) -> MutexGuard<'_, HashMap<OwnedRoomId, usize>> {
        self.open.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Hands the open rooms to the room list service, in the background. Its next sync request
    /// goes out at once with them.
    fn send(self: &Arc<Self>) {
        let this = self.clone();
        runtime::handle().spawn(async move {
            let _sending = this.sending.lock().await;
            let rooms: Vec<OwnedRoomId> = this.open().keys().cloned().collect();
            let rooms: Vec<&RoomId> = rooms.iter().map(|room| &**room).collect();
            this.service.set_room_subscriptions(&rooms).await;
        });
    }
}

/// Keeps a room subscribed while a timeline of it is open (see [`RoomSubscriptions::hold`]).
pub(super) struct RoomSubscription {
    subscriptions: Weak<RoomSubscriptions>,
    room: OwnedRoomId,
}

impl Drop for RoomSubscription {
    fn drop(&mut self) {
        let Some(subscriptions) = self.subscriptions.upgrade() else {
            return;
        };
        {
            let mut open = subscriptions.open();
            if let Some(count) = open.get_mut(&self.room) {
                *count = count.saturating_sub(1);
                if *count == 0 {
                    open.remove(&self.room);
                }
            }
        }
        subscriptions.send();
    }
}
