//! People written into message text by their user ID, shown by name in notifications.
//!
//! Mentions are sent as the person's user ID (`@alice:example.org`, see `outgoing`), and other
//! clients may write user IDs or `matrix.to` links to people too. A notification shows them as
//! `@Name`: the person's name in the room, else their global name; an ID nobody has a name for
//! stays as it is. In HTML only the text changes (not links' targets, nor code).

use std::{collections::HashMap, ops::Range, sync::Arc, time::Duration};

use futures_util::future::join_all;
use matrix_sdk::{
    Room,
    ruma::{
        OwnedUserId, UserId,
        html::{Html, NodeRef},
    },
};

use super::people::People;
use estuary_base::api::types::MessageBody;

/// At most this many people are looked up per message.
const MAX_PEOPLE: usize = 10;

/// `body` with the people written by user ID shown by name (see the module docs), waiting at
/// most `wait` for names from the server.
pub(super) async fn name_people(
    room: &Room,
    people: &Arc<People>,
    body: MessageBody,
    wait: Duration,
) -> MessageBody {
    let mut users: Vec<OwnedUserId> = Vec::new();
    {
        let mut add = |found: Vec<OwnedUserId>| {
            for user in found {
                if users.len() < MAX_PEOPLE && !users.contains(&user) {
                    users.push(user);
                }
            }
        };
        match &body {
            MessageBody::Text { text, html }
            | MessageBody::Emote { text, html }
            | MessageBody::Notice { text, html } => {
                add(user_ids(text));
                if let Some(html) = html {
                    add(user_ids_in_html(html));
                }
            }
            MessageBody::Media { caption, .. } => add(user_ids(caption)),
            _ => {}
        }
    }
    if users.is_empty() {
        return body;
    }
    let lookups = users.iter().map(|user| async move {
        let person = people.lookup_within(room, user, wait).await;
        Some((user.clone(), person.name?))
    });
    let names: HashMap<OwnedUserId, String> =
        join_all(lookups).await.into_iter().flatten().collect();
    if names.is_empty() {
        return body;
    }
    let html_with_names = |html: Option<String>| html.map(|h| replace_in_html(&h, &names));
    match body {
        MessageBody::Text { text, html } => MessageBody::Text {
            text: replace(&text, &names),
            html: html_with_names(html),
        },
        MessageBody::Emote { text, html } => MessageBody::Emote {
            text: replace(&text, &names),
            html: html_with_names(html),
        },
        MessageBody::Notice { text, html } => MessageBody::Notice {
            text: replace(&text, &names),
            html: html_with_names(html),
        },
        MessageBody::Media {
            kind,
            caption,
            media,
            caption_html,
        } => MessageBody::Media {
            kind,
            caption: replace(&caption, &names),
            media,
            caption_html,
        },
        other => other,
    }
}

/// The people written in `text`, in order (each once).
pub(super) fn user_ids(text: &str) -> Vec<OwnedUserId> {
    let mut users: Vec<OwnedUserId> = Vec::new();
    for (_, user) in find(text) {
        if !users.contains(&user) {
            users.push(user);
        }
    }
    users
}

/// `text` with each person written in it that `names` has a name for as `@Name`.
pub(super) fn replace(text: &str, names: &HashMap<OwnedUserId, String>) -> String {
    let mut out = String::with_capacity(text.len());
    let mut at = 0;
    for (range, user) in find(text) {
        let Some(name) = names.get(&user) else {
            continue;
        };
        out.push_str(&text[at..range.start]);
        out.push('@');
        out.push_str(name.trim_start_matches('@'));
        at = range.end;
    }
    out.push_str(&text[at..]);
    out
}

/// The people written in the text of `html` (not in links' targets, nor in code).
pub(super) fn user_ids_in_html(html: &str) -> Vec<OwnedUserId> {
    let mut users = Vec::new();
    for node in Html::parse(html).children() {
        visit_text(&node, &mut |text| {
            for user in user_ids(text) {
                if !users.contains(&user) {
                    users.push(user);
                }
            }
            None
        });
    }
    users
}

/// `html` with the people written in its text shown by name (see [`replace`]).
pub(super) fn replace_in_html(html: &str, names: &HashMap<OwnedUserId, String>) -> String {
    let parsed = Html::parse(html);
    let mut changed = false;
    for node in parsed.children() {
        visit_text(&node, &mut |text| {
            let new = replace(text, names);
            (new != text).then(|| {
                changed = true;
                new
            })
        });
    }
    if changed {
        parsed.to_string()
    } else {
        html.to_owned()
    }
}

/// Calls `f` with each text in `node` outside code; text it returns replaces the old.
fn visit_text(node: &NodeRef, f: &mut dyn FnMut(&str) -> Option<String>) {
    if let Some(element) = node.as_element()
        && matches!(&*element.name.local, "code" | "pre")
    {
        return;
    }
    if let Some(text) = node.as_text() {
        let new = f(&text.borrow());
        if let Some(new) = new {
            *text.borrow_mut() = new.into();
        }
    }
    for child in node.children() {
        visit_text(&child, f);
    }
}

/// Where people are written in `text`: user IDs (`@alice:example.org`), `matrix.to` links to
/// people (`https://matrix.to/#/@alice:example.org`) and `matrix:u/alice:example.org` URIs.
fn find(text: &str) -> Vec<(Range<usize>, OwnedUserId)> {
    let bytes = text.as_bytes();
    let mut found = Vec::new();
    let mut i = 0;
    while i < bytes.len() {
        let starts_word = i == 0 || !is_word(bytes[i - 1]);
        let person = if !starts_word {
            None
        } else if bytes[i] == b'@' {
            user_id_at(text, i)
        } else if matches!(bytes[i], b'h' | b'H' | b'm' | b'M') {
            link_at(text, i)
        } else {
            None
        };
        match person {
            Some((end, user)) => {
                found.push((i..end, user));
                i = end;
            }
            None => i += 1,
        }
    }
    found
}

/// Letters, digits and what joins them into one word (an email address, a path).
fn is_word(byte: u8) -> bool {
    byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'.' | b'-' | b'+' | b'=' | b'/' | b'@')
}

fn is_localpart(byte: u8) -> bool {
    byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'.' | b'-' | b'+' | b'=' | b'/')
}

/// The user ID starting at `start` (an `@`) and where it ends.
fn user_id_at(text: &str, start: usize) -> Option<(usize, OwnedUserId)> {
    let bytes = text.as_bytes();
    if bytes.get(start) != Some(&b'@') {
        return None;
    }
    let mut i = start + 1;
    while i < bytes.len() && is_localpart(bytes[i]) {
        i += 1;
    }
    if i == start + 1 || bytes.get(i) != Some(&b':') {
        return None;
    }
    let end = server_name_end(bytes, i + 1)?;
    let user = UserId::parse(&text[start..end]).ok()?;
    Some((end, user))
}

/// Where the server name starting at `start` ends (with its port, if any).
fn server_name_end(bytes: &[u8], start: usize) -> Option<usize> {
    let mut i = start;
    if bytes.get(i) == Some(&b'[') {
        // An IPv6 address.
        i += 1;
        while i < bytes.len() && bytes[i] != b']' {
            if !(bytes[i].is_ascii_hexdigit() || matches!(bytes[i], b':' | b'.')) {
                return None;
            }
            i += 1;
        }
        if i == bytes.len() {
            return None;
        }
        i += 1;
    } else {
        while i < bytes.len()
            && (bytes[i].is_ascii_alphanumeric() || matches!(bytes[i], b'.' | b'-'))
        {
            i += 1;
        }
        // A full stop or dash after it ends the sentence, not the name.
        while i > start && matches!(bytes[i - 1], b'.' | b'-') {
            i -= 1;
        }
        if i == start {
            return None;
        }
    }
    if bytes.get(i) == Some(&b':') {
        let digits = bytes[i + 1..]
            .iter()
            .take_while(|b| b.is_ascii_digit())
            .count();
        if digits > 0 {
            i += 1 + digits;
        }
    }
    Some(i)
}

/// The link to a person starting at `start` and where it ends (with its query, if any).
fn link_at(text: &str, start: usize) -> Option<(usize, OwnedUserId)> {
    const MATRIX_TO: [&str; 2] = ["https://matrix.to/#/", "http://matrix.to/#/"];
    const MATRIX_URI: &str = "matrix:u/";
    let rest = &text[start..];
    let starts_with = |prefix: &str| {
        rest.get(..prefix.len())
            .is_some_and(|head| head.eq_ignore_ascii_case(prefix))
    };
    if let Some(prefix) = MATRIX_TO.iter().find(|prefix| starts_with(prefix)) {
        let path_start = start + prefix.len();
        let path_end = path_start
            + text[path_start..]
                .find(ends_link)
                .unwrap_or(text.len() - path_start);
        let decoded = percent_decode(&text[path_start..path_end]);
        let (end_in_decoded, user) = user_id_at(&decoded, 0)?;
        // The whole path must be the user ID (not a message link, say), give or take
        // punctuation after it.
        let tail = &decoded[end_in_decoded..];
        if !tail
            .chars()
            .all(|c| matches!(c, '.' | ',' | ';' | ':' | '!' | '?'))
        {
            return None;
        }
        let end = if tail.is_empty() {
            path_end
        } else {
            path_end - tail.len()
        };
        return Some((query_end(text, end), user));
    }
    if starts_with(MATRIX_URI) {
        let id_start = start + MATRIX_URI.len();
        let candidate = format!("@{}", &text[id_start..]);
        let (end_in_candidate, user) = user_id_at(&candidate, 0)?;
        return Some((query_end(text, id_start + end_in_candidate - 1), user));
    }
    None
}

/// What ends a link written in text.
fn ends_link(c: char) -> bool {
    c.is_whitespace() || matches!(c, '?' | '"' | '\'' | '<' | '>' | '(' | ')' | '[' | ']')
}

/// Where a link's `?query` starting at `end` ends (`end` if it has none).
fn query_end(text: &str, end: usize) -> usize {
    if !text[end..].starts_with('?') {
        return end;
    }
    let query = &text[end..];
    let len = query
        .find(|c: char| c.is_whitespace() || matches!(c, '"' | '\'' | '<' | '>' | ')'))
        .unwrap_or(query.len());
    // Punctuation after it ends the sentence.
    let trimmed = query[..len].trim_end_matches(['.', ',', ';', ':', '!']);
    end + trimmed.len()
}

/// `%40` and `%3A` (and other escapes) decoded; text that isn't valid UTF-8 afterwards is kept
/// as it was.
fn percent_decode(text: &str) -> String {
    if !text.contains('%') {
        return text.to_owned();
    }
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%'
            && let Some(hex) = text.get(i + 1..i + 3)
            && let Ok(byte) = u8::from_str_radix(hex, 16)
        {
            out.push(byte);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| text.to_owned())
}

#[cfg(test)]
mod tests {
    use matrix_sdk::ruma::user_id;

    use super::*;

    fn names() -> HashMap<OwnedUserId, String> {
        HashMap::from([
            (
                user_id!("@alice:example.org").to_owned(),
                "Alice".to_owned(),
            ),
            (user_id!("@bob:matrix.org").to_owned(), "Bob <B>".to_owned()),
        ])
    }

    #[test]
    fn finds_bare_user_ids() {
        assert_eq!(
            user_ids("@alice:example.org hi, and @bob:matrix.org."),
            vec![
                user_id!("@alice:example.org").to_owned(),
                user_id!("@bob:matrix.org").to_owned()
            ]
        );
        assert_eq!(
            user_ids("(@carol:example.com:8448) @alice:example.org @alice:example.org"),
            vec![
                user_id!("@carol:example.com:8448").to_owned(),
                user_id!("@alice:example.org").to_owned()
            ]
        );
    }

    #[test]
    fn skips_what_is_not_a_user_id() {
        assert!(user_ids("mail bob@example.org:8080 or @room, @alice, @:x, @a:").is_empty());
        assert!(user_ids("a path/@alice:example.org").is_empty());
    }

    #[test]
    fn replaces_bare_user_ids() {
        assert_eq!(
            replace("@alice:example.org: hi @bob:matrix.org!", &names()),
            "@Alice: hi @Bob <B>!"
        );
        assert_eq!(replace("ask @alice:example.org.", &names()), "ask @Alice.");
        // Nobody knows a name: the ID stays.
        assert_eq!(
            replace("hi @dave:example.org and @alice:example.org", &names()),
            "hi @dave:example.org and @Alice"
        );
        assert_eq!(replace("héllo wörld", &names()), "héllo wörld");
    }

    #[test]
    fn replaces_links_to_people() {
        assert_eq!(
            replace("see https://matrix.to/#/@alice:example.org.", &names()),
            "see @Alice."
        );
        assert_eq!(
            replace(
                "https://matrix.to/#/%40alice%3Aexample.org?via=x hi",
                &names()
            ),
            "@Alice hi"
        );
        assert_eq!(
            replace("matrix:u/alice:example.org?action=chat, hi", &names()),
            "@Alice, hi"
        );
        // A message link stays.
        assert_eq!(
            replace("https://matrix.to/#/!room:example.org/$event", &names()),
            "https://matrix.to/#/!room:example.org/$event"
        );
        assert_eq!(
            user_ids("https://matrix.to/#/@alice:example.org/extra"),
            Vec::<OwnedUserId>::new()
        );
    }

    #[test]
    fn replaces_text_in_html_only() {
        let html = r#"<a href="https://matrix.to/#/@alice:example.org">@alice:example.org</a> and <b>@bob:matrix.org</b> <code>@alice:example.org</code>"#;
        assert_eq!(
            user_ids_in_html(html),
            vec![
                user_id!("@alice:example.org").to_owned(),
                user_id!("@bob:matrix.org").to_owned()
            ]
        );
        assert_eq!(
            replace_in_html(html, &names()),
            r#"<a href="https://matrix.to/#/@alice:example.org">@Alice</a> and <b>@Bob &lt;B&gt;</b> <code>@alice:example.org</code>"#
        );
        let untouched = "<p>nobody <i>here</i></p>";
        assert_eq!(replace_in_html(untouched, &names()), untouched);
    }
}
