//! References to rooms in the composer (Matrix): the rooms and spaces "#" suggests.

pub use estuary_base::api::references_extra::MatrixRoomSuggestion;

use super::EstuaryCore;
use crate::{error::CoreError, runtime};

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
