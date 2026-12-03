//! Rooms and spaces suggested in the composer (Matrix). The API is in estuary-core's
//! `api/references_extra.rs`.

/// A room or space of a Matrix account, suggested when the user types "#".
#[derive(Debug, Clone, PartialEq, estuary_ffi::Record)]
pub struct MatrixRoomSuggestion {
    pub room_id: String,
    pub name: String,
    /// The room's main address (`#name:server`), if it has one: links use it rather than the ID.
    pub canonical_alias: Option<String>,
    /// For `load_avatar`.
    pub avatar_url: Option<String>,
    pub is_space: bool,
}
