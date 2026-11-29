//! References to rooms in the composer (Matrix): the rooms and spaces "#" suggests.

use super::EstuaryCore;
use crate::{error::CoreError, runtime};

/// A room or space of a Matrix account, suggested when the user types "#".
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct MatrixRoomSuggestion {
    pub room_id: String,
    pub name: String,
    /// The room's main address (`#name:server`), if it has one: links use it rather than the ID.
    pub canonical_alias: Option<String>,
    /// For `load_avatar`.
    pub avatar_url: Option<String>,
    pub is_space: bool,
}

#[uniffi::export]
impl EstuaryCore {
    /// The joined rooms and spaces of Matrix account `account_id` (not direct chats) whose name or
    /// address contains `query`, best matches first, at most `limit`. Reads only what the account
    /// has synced (no network).
    pub async fn matrix_room_suggestions(
        &self,
        account_id: String,
        query: String,
        limit: u32,
    ) -> Result<Vec<MatrixRoomSuggestion>, CoreError> {
        let shared = self.shared.clone();
        runtime::run(async move {
            let network = shared.accounts.get(&account_id)?;
            crate::networks::matrix::references::room_suggestions(
                &*network,
                &query,
                usize::try_from(limit).unwrap_or(usize::MAX),
            )
        })
        .await
    }
}
