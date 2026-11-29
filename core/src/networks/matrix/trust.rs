//! Verifying other people: how far their cryptographic identity is trusted, asking them to
//! verify (an emoji comparison in a direct chat), accepting an identity that changed, and the
//! verification requests they send to the user.

use std::sync::Arc;

use matrix_sdk::{
    Client,
    encryption::verification::VerificationRequest,
    event_handler::EventHandlerDropGuard,
    ruma::{
        OwnedUserId, UserId,
        events::room::message::{MessageType, OriginalSyncRoomMessageEvent},
    },
};
use matrix_sdk_base::crypto::{IdentityState, RoomIdentityProvider};
use tokio::sync::mpsc;
use tracing::warn;

use crate::{api::matrix_account::UserTrust, error::CoreError};

fn parse_user(user_id: &str) -> Result<OwnedUserId, CoreError> {
    UserId::parse(user_id.trim())
        .map_err(|e| CoreError::invalid_argument(format!("bad user id {user_id}: {e}")))
}

fn crypto_error(action: &str, error: impl std::fmt::Display) -> CoreError {
    CoreError::network(format!("{action}: {error}"))
}

/// How far the user trusts `user_id`'s identity. Asks the server for their current keys first,
/// so a changed identity shows up; offline, what is known locally.
pub(crate) async fn user_trust(client: &Client, user_id: &str) -> Result<UserTrust, CoreError> {
    let user_id = parse_user(user_id)?;
    if client.user_id() == Some(&*user_id) {
        return Ok(UserTrust::Yourself);
    }
    let encryption = client.encryption();
    let identity = match encryption.request_user_identity(&user_id).await {
        Ok(identity) => identity,
        Err(e) => {
            warn!("cannot ask the server for someone's keys: {e}");
            encryption
                .get_user_identity(&user_id)
                .await
                .map_err(|e| crypto_error("cannot load their identity", e))?
        }
    };
    let Some(identity) = identity else {
        return Ok(UserTrust::NoIdentity);
    };
    Ok(if identity.is_verified() {
        UserTrust::Verified
    } else if identity.has_verification_violation() {
        UserTrust::VerificationBroken
    } else if identity_changed(client, &user_id).await {
        UserTrust::IdentityChanged
    } else {
        UserTrust::NotVerified
    })
}

/// Whether `user_id`'s identity changed since it was first seen ("pinned") without the user
/// acknowledging it. Only the crypto crate knows; matrix-sdk exposes it through rooms, and any
/// room will do (the identity is looked up by user).
async fn identity_changed(client: &Client, user_id: &UserId) -> bool {
    let Some(room) = client.rooms().into_iter().next() else {
        return false;
    };
    match room.user_identity(user_id).await {
        Some(identity) => room.state_of(&identity) == IdentityState::PinViolation,
        None => false,
    }
}

/// Asks `user_id` to verify: a request in the direct chat with them (created if there is
/// none). Follow it with [`crate::api::MatrixVerification`].
pub(crate) async fn request_verification(
    client: &Client,
    user_id: &str,
) -> Result<VerificationRequest, CoreError> {
    let user_id = parse_user(user_id)?;
    if client.user_id() == Some(&*user_id) {
        return Err(CoreError::invalid_argument(
            "verify your own sessions from Settings › Verification",
        ));
    }
    let identity = client
        .encryption()
        .request_user_identity(&user_id)
        .await
        .map_err(|e| crypto_error("cannot load their identity", e))?
        .ok_or_else(|| {
            CoreError::unsupported(
                "they haven't set up encryption (no cross-signing identity), so they can't be verified yet",
            )
        })?;
    identity
        .request_verification()
        .await
        .map_err(|e| crypto_error("cannot ask them to verify", e))
}

/// Accepts `user_id`'s current identity: after it changed without a verification ("pin" it),
/// or, if they were verified before, stops expecting the old verification.
pub(crate) async fn accept_identity(client: &Client, user_id: &str) -> Result<(), CoreError> {
    let user_id = parse_user(user_id)?;
    let identity = client
        .encryption()
        .get_user_identity(&user_id)
        .await
        .map_err(|e| crypto_error("cannot load their identity", e))?
        .ok_or_else(|| CoreError::not_found("their identity"))?;
    let result = if identity.has_verification_violation() {
        identity.withdraw_verification().await
    } else {
        identity.pin().await
    };
    result.map_err(|e| crypto_error("cannot accept their identity", e))
}

/// A verification request someone else sent to the user: (account id, their user id, request).
pub(crate) type IncomingUserRequest = (Arc<str>, String, VerificationRequest);

/// Sends verification requests other people send to the user (in a direct chat) to `tx`, until
/// the returned guard is dropped.
pub(crate) fn watch_incoming(
    client: &Client,
    account_id: Arc<str>,
    tx: mpsc::UnboundedSender<IncomingUserRequest>,
) -> EventHandlerDropGuard {
    let handle = client.add_event_handler(
        move |event: OriginalSyncRoomMessageEvent, client: Client| {
            let (tx, account_id) = (tx.clone(), account_id.clone());
            async move {
                let MessageType::VerificationRequest(content) = &event.content.msgtype else {
                    return;
                };
                let own = client.user_id();
                if own != Some(&*content.to) || own == Some(&*event.sender) {
                    return;
                }
                let Some(request) = client
                    .encryption()
                    .get_verification_request(&event.sender, &event.event_id)
                    .await
                else {
                    return;
                };
                if request.we_started()
                    || request.is_done()
                    || request.is_cancelled()
                    || request.is_passive()
                {
                    return;
                }
                let _ = tx.send((account_id, event.sender.to_string(), request));
            }
        },
    );
    client.event_handler_drop_guard(handle)
}
