//! Verifying other people: how far their cryptographic identity is trusted, asking them to
//! verify (an emoji comparison in the direct chat), accepting an identity that changed, and the
//! verification requests they send to the user.

use matrix_sdk::{
    Client,
    encryption::verification::VerificationRequest,
    ruma::{
        OwnedUserId, UserId,
        events::room::message::{MessageType, OriginalSyncRoomMessageEvent},
    },
};
use matrix_sdk_base::crypto::{IdentityState, RoomIdentityProvider};
use tokio::sync::broadcast;
use tracing::warn;

use super::MatrixNetwork;
use estuary_base::{api::matrix_account::UserTrust, error::CoreError};

/// A verification request to follow, with what keeps its chat subscribed while it lasts.
/// estuary-core turns it into the `MatrixVerification` object Kotlin drives.
pub struct FollowedVerification {
    pub request: VerificationRequest,
    pub hold: Option<Box<dyn std::any::Any + Send + Sync>>,
}

fn parse_user(user_id: &str) -> Result<OwnedUserId, CoreError> {
    UserId::parse(user_id.trim())
        .map_err(|e| CoreError::invalid_argument(format!("bad user id {user_id}: {e}")))
}

fn crypto_error(action: &str, error: impl std::fmt::Display) -> CoreError {
    CoreError::network(format!("{action}: {error}"))
}

impl MatrixNetwork {
    /// How far the user trusts `user_id`'s identity. Asks the server for their current keys
    /// first, so a changed identity shows up; offline, what is known locally.
    pub async fn user_trust(&self, user_id: &str) -> Result<UserTrust, CoreError> {
        let client = &self.client;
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

    /// Asks `user_id` to verify: a request in the direct chat with them (made if there is none),
    /// followed by an emoji comparison.
    pub async fn verify_user(&self, user_id: &str) -> Result<FollowedVerification, CoreError> {
        let user_id = parse_user(user_id)?;
        if self.client.user_id() == Some(&*user_id) {
            return Err(CoreError::invalid_argument(
                "verify your own sessions from Settings › Verification",
            ));
        }
        let identity = self
            .client
            .encryption()
            .request_user_identity(&user_id)
            .await
            .map_err(|e| crypto_error("cannot load their identity", e))?
            .ok_or_else(|| {
                CoreError::unsupported(
                    "they haven't set up encryption (no cross-signing identity), so they can't be verified yet",
                )
            })?;
        let request = identity
            .request_verification()
            .await
            .map_err(|e| crypto_error("cannot ask them to verify", e))?;
        Ok(self.follow_verification(request))
    }

    /// Follows a verification request. One in a chat (with another person) keeps that chat
    /// subscribed meanwhile, so each step of the other side arrives even when several come at
    /// once.
    pub fn follow_verification(&self, request: VerificationRequest) -> FollowedVerification {
        let hold = request.room_id().map(|room| {
            Box::new(self.subscriptions.hold(room)) as Box<dyn std::any::Any + Send + Sync>
        });
        FollowedVerification { request, hold }
    }

    /// Accepts `user_id`'s current identity: after it changed without a verification ("pins"
    /// it), or, if they were verified before, stops expecting the old verification.
    pub async fn accept_identity(&self, user_id: &str) -> Result<(), CoreError> {
        let user_id = parse_user(user_id)?;
        let identity = self
            .client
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

/// Sends verification requests that other people send to the user (in a direct chat) to
/// `requests`, next to those from the user's own sessions.
pub(super) fn forward_incoming(client: &Client, requests: broadcast::Sender<VerificationRequest>) {
    client.add_event_handler(move |event: OriginalSyncRoomMessageEvent, client: Client| {
        let requests = requests.clone();
        async move {
            let MessageType::VerificationRequest(content) = &event.content.msgtype else {
                return;
            };
            let own = client.user_id();
            if own != Some(&*content.to) || own == Some(&*event.sender) {
                return;
            }
            // Unknown when it is too old, or was handled already.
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
            let _ = requests.send(request);
        }
    });
}
