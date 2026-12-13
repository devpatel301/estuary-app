//! Names and pictures of people the store doesn't know.
//!
//! Sliding sync loads room members lazily: the store has the members who sent the messages that
//! were synced, but not the senders of older messages loaded by scrolling back, nor people who
//! only read or reacted. Their names are looked up on the server, once per room and person in a
//! session: their member event in the room (their name there), else their profile (their global
//! name). At most a few lookups run at once, and a failed one is retried only after a while.
//! Names found in the background are announced on [`People::learned`].

use std::{
    collections::HashMap,
    sync::{Arc, Mutex, MutexGuard, PoisonError},
    time::{Duration, Instant},
};

use matrix_sdk::{
    Room,
    ruma::{
        OwnedRoomId, OwnedUserId, RoomId, UserId,
        api::{client::state::get_state_event_for_key, error::ErrorKind},
        events::{StateEventType, room::member::RoomMemberEventContent},
        profile::{AvatarUrl, DisplayName},
    },
};
use tokio::sync::{OnceCell, Semaphore, broadcast};
use tracing::debug;

use estuary_base::runtime;

/// Lookups running at once.
const CONCURRENT: usize = 4;
/// A lookup that failed (not "no such person", but e.g. no connection) waits this long.
const RETRY_AFTER: Duration = Duration::from_secs(120);
/// Lookups remembered; past this they are all forgotten (they're cheap to redo).
const REMEMBERED: usize = 4096;

/// A person's name and picture (`mxc://` URL) in a room.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub(super) struct Person {
    pub(super) name: Option<String>,
    pub(super) avatar: Option<String>,
}

/// A name found on the server, or found in the store by [`People::request`].
#[derive(Debug, Clone)]
pub(super) struct Learned {
    pub(super) room_id: OwnedRoomId,
    pub(super) user_id: OwnedUserId,
    pub(super) person: Person,
}

type Key = (OwnedRoomId, OwnedUserId);

/// What the server said about people the store doesn't know, for the session.
pub(super) struct People {
    found: Mutex<HashMap<Key, Arc<OnceCell<Person>>>>,
    failed: Mutex<HashMap<Key, Instant>>,
    permits: Semaphore,
    learned: broadcast::Sender<Learned>,
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

impl People {
    pub(super) fn new() -> Arc<Self> {
        Arc::new(Self {
            found: Mutex::default(),
            failed: Mutex::default(),
            permits: Semaphore::new(CONCURRENT),
            learned: broadcast::channel(64).0,
        })
    }

    /// Names found from now on (see [`Learned`]).
    pub(super) fn learned(&self) -> broadcast::Receiver<Learned> {
        self.learned.subscribe()
    }

    /// What an earlier lookup found about `user` in `room`. Makes no request.
    pub(super) fn cached(&self, room: &RoomId, user: &UserId) -> Option<Person> {
        let key = (room.to_owned(), user.to_owned());
        lock(&self.found).get(&key)?.get().cloned()
    }

    /// `user`'s name and picture in `room`: from the store, else from the server (once a session;
    /// concurrent callers share the request). Without a name if nobody knows one.
    pub(super) async fn lookup(&self, room: &Room, user: &UserId) -> Person {
        let stored = stored(room, user).await;
        if stored.name.is_some() {
            return stored;
        }
        let key = (room.room_id().to_owned(), user.to_owned());
        let cell = {
            if lock(&self.failed)
                .get(&key)
                .is_some_and(|at| at.elapsed() < RETRY_AFTER)
            {
                return stored;
            }
            let mut found = lock(&self.found);
            if found.len() >= REMEMBERED && !found.contains_key(&key) {
                found.clear();
            }
            found.entry(key.clone()).or_default().clone()
        };
        let mut asked = false;
        let looked_up = cell
            .get_or_try_init(|| async {
                let _permit = self.permits.acquire().await.map_err(|_| ())?;
                asked = true;
                fetch(room, user, &stored).await
            })
            .await;
        match looked_up {
            Ok(person) => {
                // Announced once, by whoever asked, now that `cached` has it.
                if asked && person.name.is_some() {
                    self.announce(room, user, person.clone());
                }
                person.clone()
            }
            Err(()) => {
                let mut failed = lock(&self.failed);
                if failed.len() >= REMEMBERED {
                    failed.clear();
                }
                failed.insert(key, Instant::now());
                stored
            }
        }
    }

    /// [`Self::lookup`], waiting at most `wait` for the server: what the store has if it takes
    /// longer (the lookup goes on in the background, for next time).
    pub(super) async fn lookup_within(
        self: &Arc<Self>,
        room: &Room,
        user: &UserId,
        wait: Duration,
    ) -> Person {
        let stored = stored(room, user).await;
        if stored.name.is_some() {
            return stored;
        }
        let (this, room, user) = (self.clone(), room.clone(), user.to_owned());
        let lookup = runtime::handle().spawn(async move { this.lookup(&room, &user).await });
        match tokio::time::timeout(wait, lookup).await {
            Ok(Ok(person)) => person,
            _ => stored,
        }
    }

    /// Looks `user` up in `room` in the background (see [`Self::lookup`]); a name found is
    /// announced on [`Self::learned`].
    pub(super) fn request(self: &Arc<Self>, room: &Room, user: &UserId) {
        let (this, room, user) = (self.clone(), room.clone(), user.to_owned());
        runtime::handle().spawn(async move {
            let person = this.lookup(&room, &user).await;
            // In the store after all (names from the server are announced by the lookup).
            if person.name.is_some() && this.cached(room.room_id(), &user).is_none() {
                this.announce(&room, &user, person);
            }
        });
    }

    fn announce(&self, room: &Room, user: &UserId, person: Person) {
        let _ = self.learned.send(Learned {
            room_id: room.room_id().to_owned(),
            user_id: user.to_owned(),
            person,
        });
    }
}

/// `user` as the store has them in `room` (nothing if it doesn't).
async fn stored(room: &Room, user: &UserId) -> Person {
    let member = room.get_member_no_sync(user).await.ok().flatten();
    Person {
        name: member
            .as_ref()
            .and_then(|m| m.display_name())
            .and_then(non_empty),
        avatar: member
            .as_ref()
            .and_then(|m| m.avatar_url().map(ToString::to_string)),
    }
}

fn non_empty(name: &str) -> Option<String> {
    Some(name.trim())
        .filter(|n| !n.is_empty())
        .map(str::to_owned)
}

/// The server has no such member or profile, or won't say: an answer, not a failure.
fn unknown(kind: Option<&ErrorKind>) -> bool {
    matches!(kind, Some(ErrorKind::NotFound | ErrorKind::Forbidden))
}

/// `user`'s member event in `room` from the server, else their profile: at most two requests.
/// `Err` if the server couldn't be asked (to try again later).
async fn fetch(room: &Room, user: &UserId, stored: &Person) -> Result<Person, ()> {
    let client = room.client();
    let mut person = stored.clone();
    let request = get_state_event_for_key::v3::Request::new(
        room.room_id().to_owned(),
        StateEventType::RoomMember,
        user.to_string(),
    );
    match client.send(request).await {
        Ok(response) => {
            if let Ok(member) = response
                .into_content()
                .deserialize_as_unchecked::<RoomMemberEventContent>()
            {
                person.name = member.displayname.as_deref().and_then(non_empty);
                if let Some(avatar) = member.avatar_url {
                    person.avatar = Some(avatar.to_string());
                }
            }
        }
        Err(e) if unknown(e.client_api_error_kind()) => {}
        Err(e) => {
            debug!("cannot look up a room member: {e}");
            return Err(());
        }
    }
    if person.name.is_some() {
        return Ok(person);
    }
    // Someone who left, or a room that doesn't show its members: their global profile.
    match client.account().fetch_user_profile_of(user).await {
        Ok(profile) => {
            person.name = profile
                .get_static::<DisplayName>()
                .ok()
                .flatten()
                .as_deref()
                .and_then(non_empty);
            if person.avatar.is_none() {
                person.avatar = profile
                    .get_static::<AvatarUrl>()
                    .ok()
                    .flatten()
                    .map(|url| url.to_string());
            }
            Ok(person)
        }
        Err(e) if unknown(e.client_api_error_kind()) => Ok(person),
        Err(e) => {
            debug!("cannot look up a profile: {e}");
            Err(())
        }
    }
}
