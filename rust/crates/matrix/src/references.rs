//! What Matrix links in messages point at (a room, a message in it, a person), so the app can show
//! them as references with names and pictures instead of raw `matrix.to` URLs; and permalinks to
//! messages, for "Copy link".

use matrix_sdk::{
    Client, Room, RoomState,
    ruma::{
        EventId, OwnedRoomOrAliasId, OwnedServerName, RoomAliasId, RoomId, RoomOrAliasId, UserId,
        api::error::ErrorKind,
        profile::{AvatarUrl, DisplayName},
    },
};
use tracing::debug;

use super::{MatrixNetwork, convert, notify};
use estuary_base::{
    api::{
        references_extra::MatrixRoomSuggestion,
        types::{PersonReference, RoomReference},
    },
    error::CoreError,
    networks::Network,
};

/// Longest message excerpt, in characters.
const EXCERPT_CHARS: usize = 140;

fn client(network: &dyn Network) -> Result<&Client, CoreError> {
    network
        .as_any()
        .downcast_ref::<MatrixNetwork>()
        .map(MatrixNetwork::client)
        .ok_or_else(|| CoreError::invalid_argument("not a Matrix account"))
}

/// The room `room` (an ID or alias) as the account knows it, or else as its server describes it
/// (public rooms); for a link to message `event_id`, also its sender and the start of its text
/// when the user is in the room. `via`: servers that know the room, from the link.
pub async fn room(
    network: &dyn Network,
    room: &str,
    event_id: Option<&str>,
    via: &[String],
) -> Result<RoomReference, CoreError> {
    let client = client(network)?;
    let target = OwnedRoomOrAliasId::try_from(room)
        .map_err(|e| CoreError::invalid_argument(format!("not a room ID or alias: {e}")))?;
    let known = match <&RoomId>::try_from(&*target) {
        Ok(room_id) => client.get_room(room_id),
        Err(alias) => room_with_alias(client, alias),
    };
    let (mut reference, room) = match known {
        Some(room) => (describe_room(&room).await, Some(room)),
        None => {
            let via = via
                .iter()
                .filter_map(|server| OwnedServerName::try_from(server.as_str()).ok())
                .collect();
            let reference = preview(client, &target, via).await;
            let room = reference
                .room_id
                .as_deref()
                .and_then(|id| RoomId::parse(id).ok())
                .and_then(|id| client.get_room(&id));
            (reference, room)
        }
    };
    if let Some(event_id) = event_id
        && let Some(room) = room.filter(|room| room.state() == RoomState::Joined)
    {
        describe_message(&mut reference, &room, event_id).await;
    }
    Ok(reference)
}

/// A known room with `alias` as its main or alternative alias.
pub(super) fn room_with_alias(client: &Client, alias: &RoomAliasId) -> Option<Room> {
    client.rooms().into_iter().find(|room| {
        room.canonical_alias().as_deref() == Some(alias)
            || room.alt_aliases().iter().any(|other| &**other == alias)
    })
}

async fn describe_room(room: &Room) -> RoomReference {
    let name = match room.cached_display_name() {
        Some(name) => Some(name.to_string()),
        None => room.display_name().await.ok().map(|name| name.to_string()),
    };
    RoomReference {
        room_id: Some(room.room_id().to_string()),
        name,
        avatar_url: room.avatar_url().map(|url| url.to_string()),
        is_joined: room.state() == RoomState::Joined,
        sender_id: None,
        sender_name: None,
        sender_avatar_url: None,
        excerpt: None,
    }
}

/// A room the account doesn't know, from its server (room summary, directory, or public state).
/// Rooms it can't see (private, unknown alias, or offline) come back without a name.
async fn preview(
    client: &Client,
    target: &RoomOrAliasId,
    via: Vec<OwnedServerName>,
) -> RoomReference {
    match client.get_room_preview(target, via).await {
        Ok(preview) => RoomReference {
            room_id: Some(preview.room_id.to_string()),
            name: preview
                .name
                .filter(|name| !name.trim().is_empty())
                .or_else(|| preview.canonical_alias.map(|alias| alias.to_string())),
            avatar_url: preview.avatar_url.map(|url| url.to_string()),
            is_joined: preview.state == Some(RoomState::Joined),
            sender_id: None,
            sender_name: None,
            sender_avatar_url: None,
            excerpt: None,
        },
        Err(e) => {
            debug!("no preview of a linked room: {e}");
            RoomReference {
                room_id: <&RoomId>::try_from(target).ok().map(ToString::to_string),
                name: None,
                avatar_url: None,
                is_joined: false,
                sender_id: None,
                sender_name: None,
                sender_avatar_url: None,
                excerpt: None,
            }
        }
    }
}

/// Adds who sent message `event_id` of `room` and how it starts, if it's a readable message.
async fn describe_message(reference: &mut RoomReference, room: &Room, event_id: &str) {
    let Ok(event_id) = EventId::parse(event_id) else {
        return;
    };
    let event = match room.load_or_fetch_event(&event_id, None).await {
        Ok(event) => event,
        Err(e) => {
            debug!("cannot load a linked message: {e}");
            return;
        }
    };
    let Some(message) = notify::message_of(&event) else {
        return;
    };
    if let Ok(Some(member)) = room.get_member_no_sync(&message.sender).await {
        reference.sender_name = member.display_name().map(ToOwned::to_owned);
        reference.sender_avatar_url = member.avatar_url().map(ToString::to_string);
    }
    reference.sender_id = Some(message.sender.to_string());
    reference.excerpt = convert::plain_text(&message.body)
        .map(|text| excerpt(&text))
        .filter(|text| !text.is_empty());
}

/// The start of `text` on one line: whitespace collapsed, at most [`EXCERPT_CHARS`] characters.
fn excerpt(text: &str) -> String {
    let mut out = String::new();
    let mut count = 0;
    for word in text.split_whitespace() {
        let len = word.chars().count();
        let sep = usize::from(!out.is_empty());
        if count + sep + len > EXCERPT_CHARS {
            if out.is_empty() {
                out.extend(word.chars().take(EXCERPT_CHARS));
            }
            out.push('…');
            return out;
        }
        if sep == 1 {
            out.push(' ');
        }
        out.push_str(word);
        count += sep + len;
    }
    out
}

/// `user_id` as they appear in chat `chat_id` (where the link was sent), or else as their
/// profile says. Someone the server doesn't know comes back without a name.
pub async fn person(
    network: &dyn Network,
    chat_id: &str,
    user_id: &str,
) -> Result<PersonReference, CoreError> {
    let client = client(network)?;
    let user = UserId::parse(user_id)
        .map_err(|e| CoreError::invalid_argument(format!("not a Matrix ID: {e}")))?;
    if let Ok(room_id) = RoomId::parse(chat_id)
        && let Some(room) = client.get_room(&room_id)
        && let Ok(Some(member)) = room.get_member_no_sync(&user).await
    {
        return Ok(PersonReference {
            user_id: user.to_string(),
            name: member.display_name().map(ToOwned::to_owned),
            avatar_url: member.avatar_url().map(ToString::to_string),
        });
    }
    match client.account().fetch_user_profile_of(&user).await {
        Ok(profile) => Ok(PersonReference {
            user_id: user.to_string(),
            name: profile.get_static::<DisplayName>().ok().flatten(),
            avatar_url: profile
                .get_static::<AvatarUrl>()
                .ok()
                .flatten()
                .map(|url| url.to_string()),
        }),
        Err(e)
            if matches!(
                e.client_api_error_kind(),
                Some(ErrorKind::NotFound | ErrorKind::Forbidden)
            ) =>
        {
            Ok(PersonReference {
                user_id: user.to_string(),
                name: None,
                avatar_url: None,
            })
        }
        Err(e) => Err(CoreError::network(format!("cannot look up {user}: {e}"))),
    }
}

/// A `matrix.to` link to message `event_id` of room `chat_id`, with servers that can find the
/// room (the user's own when no others are known).
pub async fn message_link(
    network: &dyn Network,
    chat_id: &str,
    event_id: &str,
) -> Result<String, CoreError> {
    let client = client(network)?;
    let room_id = RoomId::parse(chat_id)
        .map_err(|e| CoreError::invalid_argument(format!("bad room id {chat_id}: {e}")))?;
    let event_id = EventId::parse(event_id)
        .map_err(|e| CoreError::invalid_argument(format!("bad event id: {e}")))?;
    let room = client
        .get_room(&room_id)
        .ok_or_else(|| CoreError::not_found(format!("room {chat_id}")))?;
    let link = room
        .matrix_to_event_permalink(event_id.clone())
        .await
        .map_err(|e| CoreError::storage(format!("cannot make the link: {e}")))?;
    if !link.via().is_empty() {
        return Ok(link.to_string());
    }
    let own = client.user_id().map(|user| user.server_name().to_owned());
    Ok(room_id.matrix_to_event_uri_via(event_id, own).to_string())
}

/// The account's joined rooms and spaces (not direct chats, replaced rooms or chat lists) whose
/// name or address contains `query`, at most `limit`: for "#" suggestions in the composer. Names
/// starting with it first, then addresses starting with it, then the rest; recently active rooms
/// first.
pub fn room_suggestions(
    network: &dyn Network,
    query: &str,
    limit: usize,
) -> Result<Vec<MatrixRoomSuggestion>, CoreError> {
    let matrix = network
        .as_any()
        .downcast_ref::<MatrixNetwork>()
        .ok_or_else(|| CoreError::invalid_argument("not a Matrix account"))?;
    let client = matrix.client();
    let query = query.trim().trim_start_matches('#').to_lowercase();
    let mut found = Vec::new();
    for room in client.joined_rooms() {
        if room.direct_targets_length() > 0 || room.is_tombstoned() || matrix.lists.hides(&room) {
            continue;
        }
        let alias = room.canonical_alias();
        let name = room
            .cached_display_name()
            .map(|name| name.to_string())
            .or_else(|| room.name())
            .filter(|name| !name.trim().is_empty())
            .or_else(|| alias.as_ref().map(ToString::to_string))
            .unwrap_or_else(|| room.room_id().to_string());
        let mut addresses: Vec<String> = alias.iter().map(ToString::to_string).collect();
        addresses.extend(room.alt_aliases().iter().map(ToString::to_string));
        let Some(rank) = suggestion_rank(&name, &addresses, &query) else {
            continue;
        };
        found.push((
            rank,
            std::cmp::Reverse(room.recency_stamp()),
            MatrixRoomSuggestion {
                room_id: room.room_id().to_string(),
                name,
                canonical_alias: alias.map(|alias| alias.to_string()),
                avatar_url: room.avatar_url().map(|url| url.to_string()),
                is_space: room.is_space(),
            },
        ));
    }
    found.sort_by_key(|a| (a.0, a.1));
    Ok(found
        .into_iter()
        .take(limit)
        .map(|(_, _, suggestion)| suggestion)
        .collect())
}

/// How well a room named `name` with `addresses` matches `query` (lower case): 0 best, `None`
/// not at all.
fn suggestion_rank(name: &str, addresses: &[String], query: &str) -> Option<u8> {
    if query.is_empty() {
        return Some(0);
    }
    let name = name.to_lowercase();
    // The part of each address before the server.
    let locals: Vec<String> = addresses
        .iter()
        .map(|address| {
            address
                .trim_start_matches('#')
                .split(':')
                .next()
                .unwrap_or_default()
                .to_lowercase()
        })
        .collect();
    if name.starts_with(query) || name.split_whitespace().any(|word| word.starts_with(query)) {
        Some(0)
    } else if locals.iter().any(|local| local.starts_with(query)) {
        Some(1)
    } else if name.contains(query) || locals.iter().any(|local| local.contains(query)) {
        Some(2)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use matrix_sdk::ruma::events::room::message::FormattedBody;

    use super::excerpt;

    #[test]
    fn matrix_links_survive_sanitizing() {
        let body = FormattedBody::html(concat!(
            r#"<a href="matrix:r/rust:example.org">room</a> "#,
            r#"<a href="https://matrix.to/#/%23rust:example.org">link</a> "#,
            r#"<a href="javascript:alert(1)">bad</a>"#,
        ));
        let html = super::convert::sanitized_html(Some(&body)).unwrap();
        assert!(
            html.contains(r#"href="matrix:r/rust:example.org""#),
            "{html}"
        );
        assert!(
            html.contains(r#"href="https://matrix.to/#/%23rust:example.org""#),
            "{html}"
        );
        assert!(!html.contains("javascript"), "{html}");
    }

    #[test]
    fn excerpts_are_one_short_line() {
        assert_eq!(excerpt("  hello\n\n  world  "), "hello world");
        assert_eq!(excerpt(""), "");
        let long = "word ".repeat(100);
        let short = excerpt(&long);
        assert!(short.ends_with('…'));
        assert!(short.chars().count() <= super::EXCERPT_CHARS + 1);
        let unbroken = "x".repeat(500);
        assert_eq!(excerpt(&unbroken).chars().count(), super::EXCERPT_CHARS + 1);
    }

    #[test]
    fn room_suggestions_rank_names_then_addresses() {
        use super::suggestion_rank;
        let addresses = vec!["#rust-lang:matrix.org".to_owned()];
        assert_eq!(suggestion_rank("The Rust Room", &addresses, ""), Some(0));
        assert_eq!(suggestion_rank("The Rust Room", &addresses, "rus"), Some(0));
        assert_eq!(
            suggestion_rank("Programming", &addresses, "rust-l"),
            Some(1)
        );
        assert_eq!(suggestion_rank("Programming", &addresses, "gram"), Some(2));
        assert_eq!(suggestion_rank("Programming", &addresses, "lang"), Some(2));
        assert_eq!(suggestion_rank("Programming", &addresses, "matrix"), None);
    }
}
