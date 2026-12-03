//! Parses what a user types to start a Matrix chat: a user ID, room ID, room alias, or a
//! `matrix.to` / `matrix:` link. A bare `alice:example.org` or `alice` is taken as a user.

use matrix_sdk::ruma::{
    MatrixToUri, MatrixUri, OwnedRoomOrAliasId, OwnedServerName, OwnedUserId, RoomAliasId, RoomId,
    ServerName, UserId, matrix_uri::MatrixId,
};

use estuary_base::error::CoreError;

#[derive(Debug, PartialEq)]
pub(super) enum ChatAddress {
    /// Open (or create) the direct chat with this user.
    User(OwnedUserId),
    /// Join this room; `via` are servers that can help resolve/join it.
    Room {
        id: OwnedRoomOrAliasId,
        via: Vec<OwnedServerName>,
    },
}

fn invalid(reason: impl std::fmt::Display) -> CoreError {
    CoreError::invalid_argument(reason.to_string())
}

/// `own_server` completes a bare localpart (`alice` → `@alice:own.server`).
pub(super) fn parse(
    input: &str,
    own_server: Option<&ServerName>,
) -> Result<ChatAddress, CoreError> {
    let input = input.trim();
    if input.is_empty() {
        return Err(invalid("enter a user, room or link"));
    }
    if input.starts_with("https://matrix.to/") || input.starts_with("http://matrix.to/") {
        let uri = MatrixToUri::parse(input)
            .map_err(|e| invalid(format!("not a valid matrix.to link: {e}")))?;
        return from_matrix_id(uri.id(), uri.via());
    }
    if input.starts_with("matrix:") {
        let uri = MatrixUri::parse(input)
            .map_err(|e| invalid(format!("not a valid matrix: link: {e}")))?;
        return from_matrix_id(uri.id(), uri.via());
    }

    let bad = |e| invalid(format!("not a valid Matrix ID ({input}): {e}"));
    match input.chars().next() {
        Some('@') => UserId::parse(input).map(ChatAddress::User).map_err(bad),
        Some('#') => RoomAliasId::parse(input)
            .map(|alias| ChatAddress::Room {
                id: alias.into(),
                via: Vec::new(),
            })
            .map_err(bad),
        Some('!') => RoomId::parse(input)
            .map(|room| {
                let via = room
                    .server_name()
                    .map(ToOwned::to_owned)
                    .into_iter()
                    .collect();
                ChatAddress::Room {
                    id: room.into(),
                    via,
                }
            })
            .map_err(bad),
        _ => {
            let user = if input.contains(':') {
                format!("@{input}")
            } else {
                let server = own_server
                    .ok_or_else(|| invalid("include the server, e.g. @alice:example.org"))?;
                format!("@{input}:{server}")
            };
            UserId::parse(&user).map(ChatAddress::User).map_err(bad)
        }
    }
}

fn from_matrix_id(id: &MatrixId, via: &[OwnedServerName]) -> Result<ChatAddress, CoreError> {
    let room = |id: OwnedRoomOrAliasId| ChatAddress::Room {
        id,
        via: via.to_vec(),
    };
    match id {
        MatrixId::User(user) => Ok(ChatAddress::User(user.clone())),
        MatrixId::Room(room_id) => Ok(room(room_id.clone().into())),
        MatrixId::RoomAlias(alias) => Ok(room(alias.clone().into())),
        MatrixId::Event(room_or_alias, _) => Ok(room(room_or_alias.clone())),
        _ => Err(invalid("this kind of link is not supported")),
    }
}

#[cfg(test)]
mod tests {
    use matrix_sdk::ruma::{server_name, user_id};

    use super::*;

    fn room(id: &str, via: &[&str]) -> ChatAddress {
        ChatAddress::Room {
            id: id.try_into().unwrap(),
            via: via.iter().map(|s| (*s).try_into().unwrap()).collect(),
        }
    }

    #[test]
    fn parses_ids_and_aliases() {
        let own = Some(server_name!("home.org"));
        assert_eq!(
            parse(" @alice:example.org ", own).unwrap(),
            ChatAddress::User(user_id!("@alice:example.org").to_owned())
        );
        assert_eq!(
            parse("#rust:example.org", own).unwrap(),
            room("#rust:example.org", &[])
        );
        assert_eq!(
            parse("!abc:example.org", own).unwrap(),
            room("!abc:example.org", &["example.org"])
        );
    }

    #[test]
    fn completes_bare_users() {
        let own = Some(server_name!("home.org"));
        assert_eq!(
            parse("bob", own).unwrap(),
            ChatAddress::User(user_id!("@bob:home.org").to_owned())
        );
        assert_eq!(
            parse("bob:other.org", own).unwrap(),
            ChatAddress::User(user_id!("@bob:other.org").to_owned())
        );
        assert!(parse("bob", None).is_err());
    }

    #[test]
    fn parses_links() {
        assert_eq!(
            parse("https://matrix.to/#/@alice:example.org", None).unwrap(),
            ChatAddress::User(user_id!("@alice:example.org").to_owned())
        );
        assert_eq!(
            parse("https://matrix.to/#/!abc:example.org?via=example.org", None).unwrap(),
            room("!abc:example.org", &["example.org"])
        );
        assert_eq!(
            parse("matrix:r/rust:example.org", None).unwrap(),
            room("#rust:example.org", &[])
        );
    }

    #[test]
    fn rejects_garbage() {
        assert!(parse("", None).is_err());
        assert!(parse("#no-server", None).is_err());
        assert!(parse("https://matrix.to/#/", None).is_err());
    }
}
