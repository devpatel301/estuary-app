//! Calls (Matrix, MatrixRTC): whether one is going on in a room, joining one (the app plays its
//! media with LiveKit), declining one that rings, and calls others start.

use std::sync::Arc;

use futures_util::StreamExt;

use super::{
    EstuaryCore,
    matrix_account::matrix_of,
    task::TaskHandle,
    types::{CallConnection, CallParticipant, ChatRef, IncomingCall},
};
use crate::{
    error::CoreError,
    networks::matrix::calls::{CallEvents, CallSession},
    runtime,
};

/// Told whether a call is going on in a room, now and on every change.
#[uniffi::export(foreign)]
pub trait CallStateListener: Send + Sync {
    fn on_call_state(&self, ongoing: bool);
}

/// Told about calls others start, from every account.
#[uniffi::export(foreign)]
pub trait IncomingCallListener: Send + Sync {
    fn on_call(&self, call: IncomingCall);
}

/// Told which chats have a call going on (all accounts), whenever that changes.
#[uniffi::export(foreign)]
pub trait ActiveCallsListener: Send + Sync {
    fn on_active_calls(&self, chats: Vec<ChatRef>);
}

/// Hears a joined call's events (on core threads: return quickly).
#[uniffi::export(foreign)]
pub trait MatrixCallListener: Send + Sync {
    /// Another device's media key: set it for `participant_id` at `index`.
    fn on_key(&self, participant_id: String, index: u32, key: Vec<u8>);
    /// The devices in the call (this one included), whenever they change.
    fn on_participants(&self, participants: Vec<CallParticipant>);
}

/// Tells `listener` each change of `states` (the first one too), until the handle is cancelled.
fn watch_states(
    mut states: futures_util::stream::BoxStream<'static, bool>,
    listener: Arc<dyn CallStateListener>,
) -> Arc<TaskHandle> {
    TaskHandle::new(runtime::handle().spawn(async move {
        let mut last = None;
        while let Some(state) = states.next().await {
            if last != Some(state) {
                last = Some(state);
                listener.on_call_state(state);
            }
        }
    }))
}

struct Events(Arc<dyn MatrixCallListener>);

impl CallEvents for Events {
    fn key(&self, participant_id: String, index: u32, key: Vec<u8>) {
        self.0.on_key(participant_id, index, key);
    }

    fn participants(&self, participants: Vec<CallParticipant>) {
        self.0.on_participants(participants);
    }
}

/// A Matrix call this device is in. Connect its media with [`Self::connection`]; [`Self::leave`]
/// when done (dropping it leaves too).
#[derive(uniffi::Object)]
pub struct MatrixCall {
    session: Arc<CallSession>,
    connection: CallConnection,
}

#[uniffi::export]
impl MatrixCall {
    /// The media server, its token, and this device's key.
    pub fn connection(&self) -> CallConnection {
        self.connection.clone()
    }

    /// Leaves the call (the others see this device go).
    pub async fn leave(&self) {
        let session = self.session.clone();
        let _ = runtime::run(async move {
            session.leave().await;
            Ok(())
        })
        .await;
    }
}

#[uniffi::export]
impl EstuaryCore {
    /// Follows whether a call (MatrixRTC) is going on in the Matrix room `chat`: the listener
    /// hears the state now and every change, until the handle is cancelled.
    pub fn matrix_watch_call(
        &self,
        chat: ChatRef,
        listener: Arc<dyn CallStateListener>,
    ) -> Result<Arc<TaskHandle>, CoreError> {
        let network = self.shared.accounts.get(&chat.account_id)?;
        let states = matrix_of(&*network)?.call_states(&chat.id)?;
        Ok(watch_states(states, listener))
    }

    /// Tells `listener` whether the user is in the call of Matrix room `chat` on any of their
    /// devices, now and whenever that changes (ringing stops when they answer elsewhere).
    pub fn matrix_watch_own_call(
        &self,
        chat: ChatRef,
        listener: Arc<dyn CallStateListener>,
    ) -> Result<Arc<TaskHandle>, CoreError> {
        let network = self.shared.accounts.get(&chat.account_id)?;
        let states = matrix_of(&*network)?.own_call_states(&chat.id)?;
        Ok(watch_states(states, listener))
    }

    /// Joins the call in the Matrix room `chat`, starting it if nobody is in it (which rings in
    /// a direct chat). `video` tells the others what kind of call it is.
    pub async fn matrix_join_call(
        &self,
        chat: ChatRef,
        video: bool,
        listener: Arc<dyn MatrixCallListener>,
    ) -> Result<Arc<MatrixCall>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            let (session, connection) = matrix_of(&*network)?
                .join_call(&chat.id, video, Arc::new(Events(listener)))
                .await?;
            Ok(Arc::new(MatrixCall {
                session,
                connection,
            }))
        })
        .await
    }

    /// Declines a call that rings in `chat` (its notification `event_id`), so the caller stops
    /// ringing.
    pub async fn matrix_decline_call(
        &self,
        chat: ChatRef,
        event_id: String,
    ) -> Result<(), CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&chat.account_id)?;
            matrix_of(&*network)?
                .decline_call(&chat.id, &event_id)
                .await
        })
        .await
    }

    /// Tells `listener` about every call others start, from every account (also accounts added
    /// later).
    pub fn subscribe_incoming_calls(
        &self,
        listener: Arc<dyn IncomingCallListener>,
    ) -> Arc<TaskHandle> {
        let registry = self.shared.accounts.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut list = registry.subscribe();
            loop {
                let networks = list.borrow_and_update().clone();
                let mut calls =
                    futures_util::stream::select_all(networks.iter().map(|n| n.incoming_calls()));
                loop {
                    tokio::select! {
                        changed = list.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        Some(call) = calls.next() => listener.on_call(call),
                    }
                }
            }
        }))
    }

    /// Tells `listener` which chats have a call going on, from every account (also accounts
    /// added later): now, then on every change. From the rooms' state; nothing is asked of the
    /// servers.
    pub fn subscribe_active_calls(
        &self,
        listener: Arc<dyn ActiveCallsListener>,
    ) -> Arc<TaskHandle> {
        let registry = self.shared.accounts.clone();
        TaskHandle::new(runtime::handle().spawn(async move {
            let mut list = registry.subscribe();
            loop {
                let networks = list.borrow_and_update().clone();
                let mut streams = futures_util::stream::select_all(networks.iter().map(|n| {
                    let account = n.id().to_string();
                    let kind = n.kind();
                    n.active_calls().map(move |ids| (account.clone(), kind, ids))
                }));
                let mut by_account: std::collections::HashMap<String, Vec<ChatRef>> =
                    std::collections::HashMap::new();
                listener.on_active_calls(Vec::new());
                loop {
                    tokio::select! {
                        changed = list.changed() => {
                            if changed.is_err() { return; }
                            break;
                        }
                        Some((account, kind, ids)) = streams.next() => {
                            let chats = ids
                                .into_iter()
                                .map(|id| ChatRef { account_id: account.clone(), network: kind, id })
                                .collect();
                            by_account.insert(account, chats);
                            listener.on_active_calls(by_account.values().flatten().cloned().collect());
                        }
                    }
                }
            }
        }))
    }
}
