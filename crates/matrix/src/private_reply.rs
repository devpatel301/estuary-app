//! Private replies on Matrix ("Reply privately", as on WhatsApp): an answer in a direct chat to
//! a message of another room.
//!
//! Matrix has no cross-room replies, and Extera Next (whose format was wanted) has no private
//! replies, so this format is Estuary's own:
//!
//! - a fallback quote above the answer, for every client, in the shape of the old Matrix reply
//!   fallback. HTML: `<blockquote><a href="{permalink}">In reply to</a> <a
//!   href="https://matrix.to/#/{sender}">{sender}</a><br>{first lines}</blockquote>{answer}`.
//!   Plain: `> <{sender}> {first line}`, `> {next lines}`, a blank line, then the answer;
//! - `chat.estuary.private_reply: { "room_id", "event_id", "sender" }`, from which Estuary shows
//!   the quote as a box (like a WhatsApp private reply) that opens the original, and hides the
//!   fallback. No copy of the original's content: the fallback's lines are the excerpt.
//!
//! There is no `m.relates_to`: the original isn't in the room.

use matrix_sdk::ruma::{EventId, RoomId, UserId};
use serde_json::{Map, Value};

use super::forward::{decode_component, encode_component, escape_html, permalink, unquote};
use estuary_base::api::types::{MediaKind, MessageBody};

/// The content key of private replies.
pub(super) const KEY: &str = "chat.estuary.private_reply";
/// The quote shows at most this many lines of the original, and about this many characters.
const QUOTE_LINES: usize = 3;
const QUOTE_CHARS: usize = 280;

/// The message a private reply answers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct Original {
    pub(super) room_id: String,
    pub(super) event_id: String,
    pub(super) sender: Option<String>,
}

/// A private reply as Estuary shows it.
#[derive(Debug, Clone, PartialEq)]
pub(super) struct PrivateReply {
    pub(super) original: Original,
    /// The quoted start of the original, from the fallback.
    pub(super) excerpt: Option<String>,
    /// The answer, without the fallback quote.
    pub(super) body: MessageBody,
}

/// The start of a message for the quote: its first lines (see [`QUOTE_LINES`]), with "…" if
/// there is more; for a file without a caption, what it is.
pub(super) fn excerpt(body: &MessageBody) -> String {
    let text = match body {
        MessageBody::Text { text, .. }
        | MessageBody::Notice { text, .. }
        | MessageBody::Emote { text, .. } => text.clone(),
        MessageBody::Media { caption, .. } if !caption.trim().is_empty() => caption.clone(),
        MessageBody::Media { kind, .. } => match kind {
            MediaKind::Image => "sent an image.",
            MediaKind::Video => "sent a video.",
            MediaKind::Audio => "sent an audio file.",
            MediaKind::Sticker => "sent a sticker.",
            MediaKind::Location => "shared a location.",
            MediaKind::File => "sent a file.",
        }
        .to_owned(),
        MessageBody::Poll { question, .. } => question.clone(),
        MessageBody::Location { description, .. } => description
            .clone()
            .unwrap_or_else(|| "shared a location.".to_owned()),
        MessageBody::Contact { contacts } => contacts
            .first()
            .map_or_else(|| "sent a contact.".to_owned(), |c| c.name.clone()),
        _ => "a message".to_owned(),
    };
    shorten(&text)
}

fn shorten(text: &str) -> String {
    let lines: Vec<&str> = text
        .trim()
        .lines()
        .map(str::trim_end)
        .filter(|line| !line.trim().is_empty())
        .collect();
    let mut quoted = lines
        .iter()
        .take(QUOTE_LINES)
        .copied()
        .collect::<Vec<_>>()
        .join("\n");
    let mut cut = lines.len() > QUOTE_LINES;
    if quoted.chars().count() > QUOTE_CHARS {
        let head: String = quoted.chars().take(QUOTE_CHARS).collect();
        quoted = match head.rfind(' ') {
            Some(at) if at > 0 => head[..at].trim_end().to_owned(),
            _ => head,
        };
        cut = true;
    }
    if cut {
        quoted.push('…');
    }
    quoted
}

/// The body and HTML of a private reply: the quote of `original` (`excerpt`, see [`excerpt`])
/// above the answer (`text`, formatted as `html` if it is). `via`: servers for the link.
pub(super) fn compose(
    text: &str,
    html: Option<&str>,
    original: &Original,
    excerpt: &str,
    via: &[&str],
) -> (String, String) {
    let sender = original.sender.as_deref().unwrap_or("someone");
    let mut plain = String::new();
    for (i, line) in excerpt.lines().enumerate() {
        if i == 0 {
            plain.push_str(&format!("> <{sender}> {line}\n"));
        } else {
            plain.push_str(&format!("> {line}\n"));
        }
    }
    if excerpt.is_empty() {
        plain.push_str(&format!("> <{sender}>\n"));
    }
    plain.push('\n');
    plain.push_str(text);

    let link = permalink(&original.room_id, &original.event_id, via);
    let quote = excerpt
        .lines()
        .map(escape_html)
        .collect::<Vec<_>>()
        .join("<br>");
    let answer = match html {
        Some(html) => html.to_owned(),
        None => escape_html(text).replace('\n', "<br>"),
    };
    let html = format!(
        "<blockquote><a href=\"{}\">In reply to</a> <a href=\"https://matrix.to/#/{}\">{}</a><br>{quote}</blockquote>{answer}",
        escape_html(&link),
        encode_component(sender),
        escape_html(sender),
    );
    (plain, html)
}

/// The extra content that says what a private reply answers.
pub(super) fn extra(original: &Original) -> Map<String, Value> {
    let mut reference = Map::new();
    reference.insert("room_id".into(), original.room_id.clone().into());
    reference.insert("event_id".into(), original.event_id.clone().into());
    if let Some(sender) = &original.sender {
        reference.insert("sender".into(), sender.clone().into());
    }
    let mut extra = Map::new();
    extra.insert(KEY.into(), Value::Object(reference));
    extra
}

/// A private reply in message `content` (JSON) whose body is `body`: what it answers, and the
/// body without the fallback quote.
pub(super) fn parse(content: &Map<String, Value>, body: &MessageBody) -> Option<PrivateReply> {
    let reference = content.get(KEY)?.as_object()?;
    let room_id = RoomId::parse(reference.get("room_id")?.as_str()?).ok()?;
    let event_id = EventId::parse(reference.get("event_id")?.as_str()?).ok()?;
    let sender = reference
        .get("sender")
        .and_then(Value::as_str)
        .and_then(|sender| UserId::parse(sender).ok())
        .map(|sender| sender.to_string());
    let (excerpt, body) = strip(body).unwrap_or((None, body.clone()));
    Some(PrivateReply {
        original: Original {
            room_id: room_id.to_string(),
            event_id: event_id.to_string(),
            sender,
        },
        excerpt,
        body,
    })
}

/// A private reply Estuary is sending (its local echo has no extra content): read from the
/// fallback, only if it is exactly Estuary's.
pub(super) fn parse_own_fallback(body: &MessageBody) -> Option<PrivateReply> {
    let html = match body {
        MessageBody::Text { html, .. } | MessageBody::Notice { html, .. } => html.as_deref()?,
        _ => return None,
    };
    let rest = html.strip_prefix("<blockquote><a href=\"")?;
    let (href, rest) = rest.split_once('"')?;
    if !rest.starts_with(">In reply to</a>") {
        return None;
    }
    let target = href
        .strip_prefix("https://matrix.to/#/")?
        .split('?')
        .next()?;
    let (room, event) = target.split_once('/')?;
    let room_id = RoomId::parse(decode_component(&unescape_html(room))?).ok()?;
    let event_id = EventId::parse(decode_component(&unescape_html(event))?).ok()?;
    let sender = rest
        .split_once("<a href=\"https://matrix.to/#/")
        .and_then(|(_, after)| after.split_once('"'))
        .and_then(|(user, _)| decode_component(&unescape_html(user)))
        .and_then(|user| UserId::parse(user).ok())
        .map(|user| user.to_string());
    let (excerpt, body) = strip(body)?;
    Some(PrivateReply {
        original: Original {
            room_id: room_id.to_string(),
            event_id: event_id.to_string(),
            sender,
        },
        excerpt,
        body,
    })
}

/// Takes a private reply's reference and fallback out of `content` (JSON), e.g. to forward
/// only the answer.
pub(super) fn remove_from(content: &mut Map<String, Value>) {
    if content.remove(KEY).is_none() {
        return;
    }
    if let Some(Value::String(body)) = content.get_mut("body")
        && let Some((_, rest)) = strip_plain(body)
    {
        *body = rest;
    }
    if let Some(Value::String(html)) = content.get_mut("formatted_body")
        && let Some(rest) = strip_html(html)
    {
        *html = rest;
    }
}

/// The excerpt of the fallback quote, and `body` without it; `None` if it has none.
fn strip(body: &MessageBody) -> Option<(Option<String>, MessageBody)> {
    let (text, html) = match body {
        MessageBody::Text { text, html }
        | MessageBody::Notice { text, html }
        | MessageBody::Emote { text, html } => (text, html.as_deref()),
        _ => return None,
    };
    let plain = strip_plain(text);
    let html = html.map(|html| strip_html(html).unwrap_or_else(|| html.to_owned()));
    let (excerpt, text) = match plain {
        Some((excerpt, rest)) => (Some(excerpt), rest),
        // No plain quote, and no HTML one to drop either: nothing to strip.
        None if html.is_none() => return None,
        None => (None, text.clone()),
    };
    let html = html.filter(|html| !html.trim().is_empty());
    let body = match body {
        MessageBody::Notice { .. } => MessageBody::Notice { text, html },
        MessageBody::Emote { .. } => MessageBody::Emote { text, html },
        _ => MessageBody::Text { text, html },
    };
    Some((excerpt.filter(|e| !e.is_empty()), body))
}

/// The quote at the start of a plain body (`> <@sender> …` lines, then a blank line): its text
/// (without the sender) and what follows.
fn strip_plain(text: &str) -> Option<(String, String)> {
    if !text.starts_with("> <") {
        return None;
    }
    let mut quote = Vec::new();
    let mut rest = text;
    while rest.starts_with('>') {
        let (line, after) = rest.split_once('\n').unwrap_or((rest, ""));
        quote.push(
            line.strip_prefix("> ")
                .unwrap_or(line.trim_start_matches('>')),
        );
        rest = after;
    }
    let rest = rest.strip_prefix('\n').unwrap_or(rest);
    if let Some(first) = quote.first_mut()
        && first.starts_with('<')
        && let Some(end) = first.find('>')
    {
        let line: &str = first;
        *first = line[end + 1..].trim_start();
    }
    Some((quote.join("\n").trim().to_owned(), rest.to_owned()))
}

/// The HTML after a leading fallback quote (a `<blockquote>` starting with an "In reply to"
/// link).
fn strip_html(html: &str) -> Option<String> {
    let html = html.trim_start();
    let end = first_quote_end(html)?;
    let quote = &html[..end];
    unquote(quote)?;
    if !quote.contains(">In reply to</a>") {
        return None;
    }
    let mut rest = html[end..].trim_start();
    while let Some(after) = ["<br>", "<br/>", "<br />"]
        .iter()
        .find_map(|br| rest.strip_prefix(br))
    {
        rest = after.trim_start();
    }
    Some(rest.to_owned())
}

/// Where the `<blockquote>` that `html` starts with ends.
fn first_quote_end(html: &str) -> Option<usize> {
    const CLOSE: &str = "</blockquote>";
    if !html.starts_with("<blockquote>") {
        return None;
    }
    let mut depth = 0usize;
    for (at, _) in html.match_indices('<') {
        let tag = &html[at..];
        if tag.starts_with("<blockquote") {
            depth += 1;
        } else if tag.starts_with(CLOSE) {
            depth = depth.checked_sub(1)?;
            if depth == 0 {
                return Some(at + CLOSE.len());
            }
        }
    }
    None
}

/// Undoes the escaping of an attribute value (as the HTML sanitizer writes it).
fn unescape_html(text: &str) -> String {
    text.replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn original() -> Original {
        Original {
            room_id: "!group:example.org".into(),
            event_id: "$msg".into(),
            sender: Some("@alice:example.org".into()),
        }
    }

    #[test]
    fn excerpts_are_short() {
        let text = |text: &str| MessageBody::Text {
            text: text.into(),
            html: None,
        };
        assert_eq!(
            excerpt(&text("one\n\ntwo\nthree\nfour")),
            "one\ntwo\nthree…"
        );
        assert_eq!(excerpt(&text("  hi  ")), "hi");
        let long = "word ".repeat(100);
        let short = excerpt(&text(&long));
        assert!(short.chars().count() <= QUOTE_CHARS + 1);
        assert!(short.ends_with("word…"));
        let image = MessageBody::Media {
            kind: MediaKind::Image,
            caption: String::new(),
            media: None,
            caption_html: None,
        };
        assert_eq!(excerpt(&image), "sent an image.");
    }

    #[test]
    fn composes_the_fallback() {
        let (plain, html) = compose(
            "Sure, see you",
            Some("Sure, <b>see</b> you"),
            &original(),
            "Lunch at 1?\nAt the usual place",
            &["example.org"],
        );
        assert_eq!(
            plain,
            "> <@alice:example.org> Lunch at 1?\n> At the usual place\n\nSure, see you"
        );
        assert_eq!(
            html,
            "<blockquote><a href=\"https://matrix.to/#/!group%3Aexample.org/%24msg?via=example.org\">In reply to</a> <a href=\"https://matrix.to/#/%40alice%3Aexample.org\">@alice:example.org</a><br>Lunch at 1?<br>At the usual place</blockquote>Sure, <b>see</b> you"
        );
        let (_, html) = compose("a < b", None, &original(), "x", &[]);
        assert!(html.ends_with("</blockquote>a &lt; b"));
    }

    #[test]
    fn reads_what_it_sends() {
        let (plain, html) = compose("Sure\nbye", None, &original(), "Lunch?", &[]);
        let mut content = Map::new();
        content.insert("msgtype".into(), "m.text".into());
        content.insert("body".into(), plain.clone().into());
        content.extend(extra(&original()));
        let body = MessageBody::Text {
            text: plain,
            html: Some(html),
        };
        let reply = parse(&content, &body).unwrap();
        assert_eq!(reply.original, original());
        assert_eq!(reply.excerpt.as_deref(), Some("Lunch?"));
        assert_eq!(
            reply.body,
            MessageBody::Text {
                text: "Sure\nbye".into(),
                html: Some("Sure<br>bye".into()),
            }
        );
        // The local echo has only the fallback.
        assert_eq!(parse_own_fallback(&body), Some(reply));
    }

    #[test]
    fn needs_a_valid_reference() {
        let body = MessageBody::Text {
            text: "hi".into(),
            html: None,
        };
        let bad = json!({ KEY: { "room_id": "not a room", "event_id": "$e" } });
        assert_eq!(parse(bad.as_object().unwrap(), &body), None);
        // A key without a fallback: the body stays as it is.
        let bare = json!({ KEY: { "room_id": "!r:s", "event_id": "$e" } });
        let reply = parse(bare.as_object().unwrap(), &body).unwrap();
        assert_eq!(reply.body, body);
        assert_eq!(reply.excerpt, None);
    }

    #[test]
    fn a_typed_quote_is_not_a_fallback() {
        let body = MessageBody::Text {
            text: "> quoted\n\nmine".into(),
            html: Some("<blockquote>quoted</blockquote>mine".into()),
        };
        assert_eq!(parse_own_fallback(&body), None);
        assert_eq!(strip_html("<blockquote>quoted</blockquote>mine"), None);
    }

    #[test]
    fn removes_itself_for_forwarding() {
        let (plain, html) = compose("answer", None, &original(), "q", &[]);
        let mut content = json!({
            "msgtype": "m.text",
            "body": plain,
            "format": "org.matrix.custom.html",
            "formatted_body": html,
        })
        .as_object()
        .cloned()
        .unwrap();
        content.extend(extra(&original()));
        remove_from(&mut content);
        assert_eq!(
            Value::Object(content),
            json!({
                "msgtype": "m.text",
                "body": "answer",
                "format": "org.matrix.custom.html",
                "formatted_body": "answer",
            })
        );
    }
}
