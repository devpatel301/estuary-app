//! Forwarded messages in the MSC4553 format, as Extera sends them.
//!
//! The original message's content goes under `org.matrix.msc4553.forwarded`, with where it came
//! from (`event_id`, `room_id`, `sender`, `origin_server_ts`). The top-level body is a fallback for
//! other clients: "Forwarded from @alice:example.org - view original message: <link>" above the
//! original text, and in HTML a bold header above the original in a `<blockquote>`. Estuary
//! shows the original content, never the fallback, and its "Forwarded" label opens the original.
//!
//! Messages Estuary forwarded before MSC4553 carry only its own mark (`chat.estuary.forwarded:
//! true`), which is still read; Estuary sends it now only for files forwarded from another
//! network (no Matrix original to point at, and no uploaded content to embed before sending).

use matrix_sdk::ruma::{EventId, RoomId, UserId, events::room::message::MessageType};
use serde_json::{Map, Value};

use super::convert;
use estuary_base::api::types::{ForwardOrigin, MessageBody};

/// MSC4553's unstable content key: the one Estuary (and Extera) send.
pub(super) const KEY: &str = "org.matrix.msc4553.forwarded";
/// The keys read, first match wins: the future stable one, the unstable one, and MSC2723's.
const KEYS: [&str; 3] = ["m.forwarded", KEY, "com.famedly.app.forwarded"];
/// Estuary's own mark from before MSC4553 (`true`).
pub(super) const ESTUARY_KEY: &str = "chat.estuary.forwarded";

/// What a message says about being forwarded.
#[derive(Debug, Default, Clone, PartialEq)]
pub(super) struct Forwarded {
    /// What to show instead of the message's own body: the original's content, or the body
    /// without the fallback. `None`: show the message as it is.
    pub(super) body: Option<MessageBody>,
    /// Where the original is, if the message says.
    pub(super) origin: Option<ForwardOrigin>,
    /// It is in the MSC4553 format (not only Estuary's old mark). Such forwards can't be edited.
    pub(super) is_msc4553: bool,
}

/// Whether event (or content) JSON may be a forward: a cheap test before parsing it.
pub(super) fn may_be_forwarded(json: &str) -> bool {
    json.contains("forwarded\"")
}

/// What message `content` (a JSON object) says about being forwarded; `None` if it isn't.
pub(super) fn parse(content: &Map<String, Value>) -> Option<Forwarded> {
    if let Some(object) = KEYS
        .iter()
        .find_map(|key| content.get(*key).and_then(Value::as_object))
    {
        let body = object
            .get("content")
            .and_then(Value::as_object)
            .filter(|inner| inner.get("body").is_some_and(Value::is_string))
            .and_then(|inner| {
                serde_json::from_value::<MessageType>(Value::Object(inner.clone())).ok()
            })
            .map(|msgtype| convert::msgtype_body(&msgtype))
            .or_else(|| {
                // No usable original: the fallback without its header, if it can be found.
                let msgtype = serde_json::from_value::<MessageType>(Value::Object(content.clone()));
                strip_body(convert::msgtype_body(&msgtype.ok()?))
            });
        return Some(Forwarded {
            body,
            origin: origin(object),
            is_msc4553: true,
        });
    }
    content
        .get(ESTUARY_KEY)
        .and_then(Value::as_bool)
        .filter(|forwarded| *forwarded)
        .map(|_| Forwarded::default())
}

/// The original's room and event, if the forwarded object names valid ones.
fn origin(object: &Map<String, Value>) -> Option<ForwardOrigin> {
    let room = RoomId::parse(object.get("room_id")?.as_str()?).ok()?;
    let event = EventId::parse(object.get("event_id")?.as_str()?).ok()?;
    Some(ForwardOrigin {
        chat_id: room.to_string(),
        event_id: event.to_string(),
        sender_id: object
            .get("sender")
            .and_then(Value::as_str)
            .and_then(|sender| UserId::parse(sender).ok())
            .map(|sender| sender.to_string()),
    })
}

/// `body` without a forward's fallback header (and the quote around the original), if it
/// starts with one.
pub(super) fn strip_body(body: MessageBody) -> Option<MessageBody> {
    match body {
        MessageBody::Text { text, html } => {
            let (text, html) = strip_text(&text, html.as_deref())?;
            Some(MessageBody::Text { text, html })
        }
        MessageBody::Notice { text, html } => {
            let (text, html) = strip_text(&text, html.as_deref())?;
            Some(MessageBody::Notice { text, html })
        }
        MessageBody::Emote { text, html } => {
            let (text, html) = strip_text(&text, html.as_deref())?;
            Some(MessageBody::Emote { text, html })
        }
        MessageBody::Media {
            kind,
            caption,
            media,
            ..
        } => Some(MessageBody::Media {
            kind,
            caption: strip_plain(&caption)?,
            media,
            // The fallback line is in the formatted caption too: shown plain.
            caption_html: None,
        }),
        _ => None,
    }
}

/// Like [`strip_body`], for a message Estuary is sending: only when the HTML header is exactly
/// Estuary's (and Extera's), so a message merely starting with "Forwarded from" stays as it is.
pub(super) fn strip_own_fallback(body: MessageBody) -> Option<MessageBody> {
    let strict = match &body {
        MessageBody::Text { html, .. }
        | MessageBody::Notice { html, .. }
        | MessageBody::Emote { html, .. } => {
            let html = html.as_deref()?;
            html.starts_with("<strong>Forwarded from <a href=\"https://matrix.to/#/")
                || html.starts_with("<strong>Forwarded message</strong>")
        }
        // A file's caption has no HTML here: the plain header, with its link.
        MessageBody::Media { caption, .. } => {
            let first = caption.lines().next().unwrap_or_default();
            first == "Forwarded message"
                || (first.starts_with("Forwarded from ")
                    && first.contains(" - view original message: https://matrix.to/#/"))
        }
        _ => false,
    };
    if strict { strip_body(body) } else { None }
}

fn strip_text(text: &str, html: Option<&str>) -> Option<(String, Option<String>)> {
    let text = strip_plain(text)?;
    let html = html
        .and_then(strip_html)
        .filter(|html| !html.trim().is_empty());
    Some((text, html))
}

/// The text after a first line of "Forwarded from …" or "Forwarded message …".
fn strip_plain(text: &str) -> Option<String> {
    let (first, rest) = text.split_once('\n').unwrap_or((text, ""));
    let first = first.trim_start();
    (first.starts_with("Forwarded from ") || first.starts_with("Forwarded message"))
        .then(|| rest.to_owned())
}

/// The HTML after a bold "Forwarded from …" header (up to its "view original message" link),
/// out of the quote around it if the whole rest is one.
fn strip_html(html: &str) -> Option<String> {
    const LINK_END: &str = "view original message</a>";
    const BOLD_END: &str = "</strong>";
    let html = html.trim_start();
    if !html.starts_with("<strong>Forwarded from") && !html.starts_with("<strong>Forwarded message")
    {
        return None;
    }
    // Only a header before the quoted original counts.
    let header = &html[..html.find("<blockquote").unwrap_or(html.len())];
    let end = match header.find(LINK_END) {
        Some(at) => {
            let end = at + LINK_END.len();
            end + if html[end..].starts_with(BOLD_END) {
                BOLD_END.len()
            } else {
                0
            }
        }
        None => header.find(BOLD_END)? + BOLD_END.len(),
    };
    let mut rest = html[end..].trim_start();
    while let Some(after) = ["<br>", "<br/>", "<br />"]
        .iter()
        .find_map(|br| rest.strip_prefix(br))
    {
        rest = after.trim_start();
    }
    Some(unquote(rest).unwrap_or(rest).to_owned())
}

/// The inside of `html` if it is one `<blockquote>` from start to end.
pub(super) fn unquote(html: &str) -> Option<&str> {
    let inner = html
        .trim()
        .strip_prefix("<blockquote>")?
        .strip_suffix("</blockquote>")?;
    let mut depth = 0usize;
    for (at, _) in inner.match_indices('<') {
        let tag = &inner[at..];
        if tag.starts_with("<blockquote") {
            depth += 1;
        } else if tag.starts_with("</blockquote>") {
            // The first quote closes before the end: there are several.
            depth = depth.checked_sub(1)?;
        }
    }
    (depth == 0).then_some(inner)
}

// --- Sending ---------------------------------------------------------------------------------

/// The forwarded object for the original event `event` (its JSON as the server has it,
/// decrypted) of room `room_id`: its content and where it is. Forwarding a forward keeps the
/// object it has (it points at the first original).
pub(super) fn object(event: &Value, room_id: &RoomId) -> Option<Map<String, Value>> {
    let content = event.get("content")?.as_object()?;
    if let Some(previous) = KEYS.iter().find_map(|key| {
        content
            .get(*key)
            .and_then(Value::as_object)
            .filter(|object| object.get("content").is_some_and(Value::is_object))
    }) {
        return Some(previous.clone());
    }
    let mut inner = content.clone();
    for key in KEYS.iter().chain(&[ESTUARY_KEY, "m.new_content"]) {
        inner.remove(*key);
    }
    super::private_reply::remove_from(&mut inner);
    // A reply's fallback quote (older clients) isn't part of the original.
    let is_reply = inner
        .get("m.relates_to")
        .and_then(Value::as_object)
        .is_some_and(|relation| relation.contains_key("m.in_reply_to"));
    if is_reply {
        if let Some(Value::String(body)) = inner.get_mut("body") {
            *body = matrix_sdk::ruma::events::room::message::sanitize::remove_plain_reply_fallback(
                body,
            )
            .to_owned();
        }
        if let Some(Value::String(html)) = inner.get_mut("formatted_body") {
            *html = without_mx_reply(html);
        }
    }
    let mut object = Map::new();
    if let Some(event_id) = event.get("event_id").and_then(Value::as_str) {
        object.insert("event_id".into(), event_id.into());
    }
    object.insert("room_id".into(), room_id.as_str().into());
    if let Some(sender) = event.get("sender").and_then(Value::as_str) {
        object.insert("sender".into(), sender.into());
    }
    if let Some(ts) = event.get("origin_server_ts").filter(|ts| ts.is_u64()) {
        object.insert("origin_server_ts".into(), ts.clone());
    }
    object.insert("content".into(), Value::Object(inner));
    Some(object)
}

/// A forwarded object for text from somewhere that isn't a Matrix message (another network):
/// the content only, so other clients say "Forwarded message".
pub(super) fn object_without_origin(text: &str, html: Option<&str>) -> Map<String, Value> {
    let mut content = Map::new();
    content.insert("msgtype".into(), "m.text".into());
    content.insert("body".into(), text.into());
    if let Some(html) = html {
        content.insert("format".into(), "org.matrix.custom.html".into());
        content.insert("formatted_body".into(), html.into());
    }
    let mut object = Map::new();
    object.insert("content".into(), Value::Object(content));
    object
}

/// Shows the text as it is now (edited, maybe) in the object's content, for a text message.
pub(super) fn show_text(object: &mut Map<String, Value>, text: &str, html: Option<&str>) {
    let Some(Value::Object(content)) = object.get_mut("content") else {
        return;
    };
    let text_like = matches!(
        content.get("msgtype").and_then(Value::as_str),
        Some("m.text" | "m.notice" | "m.emote")
    );
    if !text_like || content.get("body").and_then(Value::as_str) == Some(text) {
        return;
    }
    content.insert("body".into(), text.into());
    match html {
        Some(html) => {
            content.insert("format".into(), "org.matrix.custom.html".into());
            content.insert("formatted_body".into(), html.into());
        }
        None => {
            content.remove("format");
            content.remove("formatted_body");
        }
    }
}

/// The header of the fallback: plain (first line) and HTML.
struct Header {
    plain: String,
    html: String,
}

fn header(object: &Map<String, Value>, via: &[&str]) -> Header {
    let sender = object.get("sender").and_then(Value::as_str);
    let permalink = match (
        object.get("room_id").and_then(Value::as_str),
        object.get("event_id").and_then(Value::as_str),
    ) {
        (Some(room), Some(event)) => Some(permalink(room, event, via)),
        _ => None,
    };
    let (mut plain, mut html) = match sender {
        Some(sender) => (
            format!("Forwarded from {sender}"),
            format!(
                "Forwarded from <a href=\"https://matrix.to/#/{}\">{}</a>",
                encode_component(sender),
                escape_html(sender)
            ),
        ),
        None => (
            "Forwarded message".to_owned(),
            "Forwarded message".to_owned(),
        ),
    };
    if let Some(permalink) = permalink {
        plain.push_str(&format!(" - view original message: {permalink}"));
        html.push_str(&format!(
            " - <a href=\"{}\">view original message</a>",
            escape_html(&permalink)
        ));
    }
    Header {
        plain,
        html: format!("<strong>{html}</strong>"),
    }
}

/// The original's HTML: its formatted body, or its body escaped.
fn source_html(content: &Map<String, Value>) -> String {
    match (
        content.get("format").and_then(Value::as_str),
        content.get("formatted_body").and_then(Value::as_str),
    ) {
        (Some("org.matrix.custom.html"), Some(html)) => html.to_owned(),
        _ => escape_html(
            content
                .get("body")
                .and_then(Value::as_str)
                .unwrap_or_default(),
        )
        .replace('\n', "<br>"),
    }
}

/// The content to send for a text forward (text, notice or emote original): the original's
/// content with the fallback for other clients, as Extera makes it, without the forwarded
/// object (sent alongside, as extra content). `actor`: the original sender's name, for an
/// emote. `None` for other messages.
pub(super) fn text_content(
    object: &Map<String, Value>,
    actor: Option<&str>,
    via: &[&str],
) -> Option<Map<String, Value>> {
    let source = object.get("content")?.as_object()?;
    let msgtype = source.get("msgtype").and_then(Value::as_str)?;
    let is_emote = msgtype == "m.emote";
    if !matches!(msgtype, "m.text" | "m.notice") && !is_emote {
        return None;
    }
    let header = header(object, via);
    let mut top = source.clone();
    for key in KEYS
        .iter()
        .chain(&[ESTUARY_KEY, "m.relates_to", "m.mentions", "m.new_content"])
    {
        top.remove(*key);
    }
    let body = source
        .get("body")
        .and_then(Value::as_str)
        .unwrap_or_default();
    let html = source_html(source);
    let (line, quoted) = if is_emote {
        top.insert("msgtype".into(), "m.text".into());
        let sender = object.get("sender").and_then(Value::as_str);
        let actor = actor.or(sender).unwrap_or("Sender");
        let name = match sender {
            Some(sender) => format!(
                "<a href=\"https://matrix.to/#/{}\">{}</a>",
                encode_component(sender),
                escape_html(actor)
            ),
            None => escape_html(actor),
        };
        (
            format!("{actor} {body}"),
            format!("<em><strong>{name}</strong> {html}</em>"),
        )
    } else {
        (body.to_owned(), html)
    };
    top.insert(
        "body".into(),
        if line.is_empty() {
            header.plain
        } else {
            format!("{}\n{line}", header.plain)
        }
        .into(),
    );
    top.insert("format".into(), "org.matrix.custom.html".into());
    top.insert(
        "formatted_body".into(),
        if quoted.is_empty() {
            header.html
        } else {
            format!("{}<br><blockquote>{quoted}</blockquote>", header.html)
        }
        .into(),
    );
    top.insert("m.mentions".into(), Value::Object(Map::new()));
    Some(top)
}

/// The caption of a forwarded file, as Extera writes it: the header, and the original's caption
/// (if it had one) below it, plain and as HTML.
pub(super) fn caption(object: &Map<String, Value>, via: &[&str]) -> (String, String) {
    let header = header(object, via);
    let source = object.get("content").and_then(Value::as_object);
    let caption = source.filter(|source| {
        let body = source.get("body").and_then(Value::as_str);
        let filename = source.get("filename").and_then(Value::as_str);
        filename.is_some() && filename != body && body.is_some_and(|b| !b.is_empty())
    });
    match caption {
        Some(source) => {
            let body = source
                .get("body")
                .and_then(Value::as_str)
                .unwrap_or_default();
            (
                format!("{}\n{body}", header.plain),
                format!(
                    "{}<br><blockquote>{}</blockquote>",
                    header.html,
                    source_html(source)
                ),
            )
        }
        None => (header.plain, header.html),
    }
}

// --- Helpers ---------------------------------------------------------------------------------

/// A matrix.to link to event `event` of room `room`, with `via` servers.
pub(super) fn permalink(room: &str, event: &str, via: &[&str]) -> String {
    let mut link = format!(
        "https://matrix.to/#/{}/{}",
        encode_component(room),
        encode_component(event)
    );
    for (i, server) in via.iter().enumerate() {
        link.push(if i == 0 { '?' } else { '&' });
        link.push_str("via=");
        link.push_str(&encode_component(server));
    }
    link
}

/// Percent-encodes like JavaScript's `encodeURIComponent` (and Dart's `Uri.encodeComponent`).
pub(super) fn encode_component(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for byte in text.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'()".contains(&byte) {
            out.push(char::from(byte));
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

/// Reverses [`encode_component`] (any percent-encoding); `None` if it isn't valid UTF-8.
pub(super) fn decode_component(text: &str) -> Option<String> {
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%'
            && i + 2 < bytes.len()
            && let Some(byte) = std::str::from_utf8(&bytes[i + 1..i + 3])
                .ok()
                .and_then(|hex| u8::from_str_radix(hex, 16).ok())
        {
            out.push(byte);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

pub(super) fn escape_html(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            c => out.push(c),
        }
    }
    out
}

/// `html` without the `<mx-reply>` block of older replies.
fn without_mx_reply(html: &str) -> String {
    match (html.find("<mx-reply>"), html.find("</mx-reply>")) {
        (Some(start), Some(end)) if start < end => {
            format!("{}{}", &html[..start], &html[end + "</mx-reply>".len()..])
        }
        _ => html.to_owned(),
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn map(value: Value) -> Map<String, Value> {
        value.as_object().cloned().unwrap()
    }

    /// The event content of the issue: a text forwarded by Extera.
    fn extera_text() -> Map<String, Value> {
        map(json!({
            "msgtype": "m.text",
            "body": "Forwarded from @sanyam:example.org - view original message: https://matrix.to/#/!room%3Aexample.org/%24orig\nHello *there*",
            "format": "org.matrix.custom.html",
            "formatted_body": "<strong>Forwarded from <a href=\"https://matrix.to/#/%40sanyam%3Aexample.org\">@sanyam:example.org</a> - <a href=\"https://matrix.to/#/!room%3Aexample.org/%24orig\">view original message</a></strong><br><blockquote>Hello <em>there</em></blockquote>",
            "m.mentions": {},
            "org.matrix.msc4553.forwarded": {
                "content": {
                    "body": "Hello *there*",
                    "format": "org.matrix.custom.html",
                    "formatted_body": "Hello <em>there</em>",
                    "msgtype": "m.text",
                    "m.mentions": {}
                },
                "event_id": "$orig",
                "origin_server_ts": 1795331737618u64,
                "room_id": "!room:example.org",
                "sender": "@sanyam:example.org"
            }
        }))
    }

    #[test]
    fn shows_the_original_content() {
        let forwarded = parse(&extera_text()).unwrap();
        assert!(forwarded.is_msc4553);
        assert_eq!(
            forwarded.body,
            Some(MessageBody::Text {
                text: "Hello *there*".into(),
                html: Some("Hello <em>there</em>".into()),
            })
        );
        assert_eq!(
            forwarded.origin,
            Some(ForwardOrigin {
                chat_id: "!room:example.org".into(),
                event_id: "$orig".into(),
                sender_id: Some("@sanyam:example.org".into()),
            })
        );
    }

    #[test]
    fn reads_the_stable_and_legacy_keys() {
        for key in ["m.forwarded", "com.famedly.app.forwarded"] {
            let content = map(json!({
                "msgtype": "m.text",
                "body": "fallback",
                key: { "content": { "msgtype": "m.text", "body": "original" } }
            }));
            let forwarded = parse(&content).unwrap();
            assert_eq!(
                forwarded.body,
                Some(MessageBody::Text {
                    text: "original".into(),
                    html: None
                })
            );
            assert_eq!(forwarded.origin, None);
        }
    }

    #[test]
    fn unusable_content_falls_back_to_stripping_the_header() {
        let mut content = extera_text();
        content[KEY]["content"] = json!({ "msgtype": "m.text" });
        let forwarded = parse(&content).unwrap();
        assert_eq!(
            forwarded.body,
            Some(MessageBody::Text {
                text: "Hello *there*".into(),
                html: Some("Hello <em>there</em>".into()),
            })
        );
        assert!(forwarded.origin.is_some());
    }

    #[test]
    fn strips_the_header_of_the_issue_example() {
        // Only "Forwarded from" bold, the links after it, no quote.
        let html = "<strong>Forwarded from</strong> <a href=\"https://matrix.to/#/@u:s\">@u:s</a> - <a href=\"https://matrix.to/#/!r:s/$e\">view original message</a> <p>Original</p>";
        assert_eq!(strip_html(html).as_deref(), Some("<p>Original</p>"));
        // Extera before MSC4553: no <br> before the quote.
        let old = "<strong>Forwarded from <a href=\"x\">@u:s</a> - <a href=\"y\">view original message</a></strong><blockquote>a<blockquote>b</blockquote></blockquote>";
        assert_eq!(
            strip_html(old).as_deref(),
            Some("a<blockquote>b</blockquote>")
        );
        // Two quotes after the header: left as they are.
        let two = "<strong>Forwarded message</strong><br><blockquote>a</blockquote>b<blockquote>c</blockquote>";
        assert_eq!(
            strip_html(two).as_deref(),
            Some("<blockquote>a</blockquote>b<blockquote>c</blockquote>")
        );
        assert_eq!(strip_html("<strong>Hi</strong>"), None);
    }

    #[test]
    fn unquotes_only_one_whole_quote() {
        assert_eq!(unquote("<blockquote>a</blockquote>"), Some("a"));
        assert_eq!(
            unquote("<blockquote>a</blockquote><blockquote>b</blockquote>"),
            None
        );
        assert_eq!(unquote("x<blockquote>a</blockquote>"), None);
    }

    #[test]
    fn strips_media_captions() {
        let body = MessageBody::Media {
            kind: estuary_base::api::types::MediaKind::Image,
            caption: "Forwarded from @u:s - view original message: https://matrix.to/#/!r/$e"
                .into(),
            media: None,
            caption_html: None,
        };
        assert_eq!(
            strip_body(body),
            Some(MessageBody::Media {
                kind: estuary_base::api::types::MediaKind::Image,
                caption: String::new(),
                media: None,
                caption_html: None,
            })
        );
    }

    #[test]
    fn reads_estuarys_old_mark() {
        let content = map(json!({ "msgtype": "m.text", "body": "hi", ESTUARY_KEY: true }));
        assert_eq!(parse(&content), Some(Forwarded::default()));
        let plain = map(json!({ "msgtype": "m.text", "body": "hi" }));
        assert_eq!(parse(&plain), None);
    }

    #[test]
    fn own_fallback_is_stripped_only_when_exact() {
        let typed = MessageBody::Text {
            text: "Forwarded from my phone\nhello".into(),
            html: None,
        };
        assert_eq!(strip_own_fallback(typed), None);
        let sent = MessageBody::Text {
            text: "Forwarded message\nhello".into(),
            html: Some(
                "<strong>Forwarded message</strong><br><blockquote>hello</blockquote>".into(),
            ),
        };
        assert_eq!(
            strip_own_fallback(sent),
            Some(MessageBody::Text {
                text: "hello".into(),
                html: Some("hello".into())
            })
        );
        let media = |caption: &str| MessageBody::Media {
            kind: estuary_base::api::types::MediaKind::File,
            caption: caption.into(),
            media: None,
            caption_html: None,
        };
        assert_eq!(
            strip_own_fallback(media(
                "Forwarded from @a:s - view original message: https://matrix.to/#/!r/$e\nnotes"
            )),
            Some(media("notes"))
        );
        assert_eq!(strip_own_fallback(media("Forwarded from my laptop")), None);
    }

    fn original_event() -> Value {
        json!({
            "type": "m.room.message",
            "event_id": "$orig",
            "sender": "@alice:example.org",
            "origin_server_ts": 1700000000000u64,
            "content": {
                "msgtype": "m.text",
                "body": "> <@bob:example.org> earlier\n\nLine one\nLine <two>",
                "m.relates_to": { "m.in_reply_to": { "event_id": "$earlier" } },
                "chat.estuary.forwarded": true
            }
        })
    }

    #[test]
    fn builds_the_object_like_extera() {
        let room = RoomId::parse("!room:example.org").unwrap();
        let object = object(&original_event(), &room).unwrap();
        assert_eq!(
            Value::Object(object),
            json!({
                "event_id": "$orig",
                "room_id": "!room:example.org",
                "sender": "@alice:example.org",
                "origin_server_ts": 1700000000000u64,
                "content": {
                    "msgtype": "m.text",
                    "body": "Line one\nLine <two>",
                    "m.relates_to": { "m.in_reply_to": { "event_id": "$earlier" } }
                }
            })
        );
    }

    #[test]
    fn forwarding_a_forward_keeps_its_object() {
        let room = RoomId::parse("!elsewhere:example.org").unwrap();
        let event = json!({ "event_id": "$fwd", "sender": "@x:y", "content": extera_text() });
        let object = object(&event, &room).unwrap();
        assert_eq!(object.get("event_id"), Some(&json!("$orig")));
        assert_eq!(object.get("room_id"), Some(&json!("!room:example.org")));
    }

    #[test]
    fn text_content_has_extera_s_fallback() {
        let room = RoomId::parse("!room:example.org").unwrap();
        let object = object(&original_event(), &room).unwrap();
        let content = text_content(&object, None, &["example.org"]).unwrap();
        let link = "https://matrix.to/#/!room%3Aexample.org/%24orig?via=example.org";
        assert_eq!(
            Value::Object(content.clone()),
            json!({
                "msgtype": "m.text",
                "body": format!("Forwarded from @alice:example.org - view original message: {link}\nLine one\nLine <two>"),
                "format": "org.matrix.custom.html",
                "formatted_body": format!("<strong>Forwarded from <a href=\"https://matrix.to/#/%40alice%3Aexample.org\">@alice:example.org</a> - <a href=\"{link}\">view original message</a></strong><br><blockquote>Line one<br>Line &lt;two&gt;</blockquote>"),
                "m.mentions": {}
            })
        );
        // What Estuary sends, Estuary reads back as the original.
        let mut sent = content;
        sent.insert(KEY.into(), Value::Object(object));
        let forwarded = parse(&sent).unwrap();
        assert_eq!(
            forwarded.body,
            Some(MessageBody::Text {
                text: "Line one\nLine <two>".into(),
                html: None
            })
        );
        // And the fallback alone strips to the same text.
        let stripped = strip_body(MessageBody::Text {
            text: sent["body"].as_str().unwrap().into(),
            html: Some(sent["formatted_body"].as_str().unwrap().into()),
        });
        assert_eq!(
            stripped,
            Some(MessageBody::Text {
                text: "Line one\nLine <two>".into(),
                html: Some("Line one<br>Line &lt;two&gt;".into())
            })
        );
    }

    #[test]
    fn emotes_become_text_with_the_actor() {
        let object = map(json!({
            "sender": "@alice:example.org",
            "content": { "msgtype": "m.emote", "body": "waves" }
        }));
        let content = text_content(&object, Some("Alice"), &[]).unwrap();
        assert_eq!(content["msgtype"], json!("m.text"));
        assert_eq!(
            content["body"],
            json!("Forwarded from @alice:example.org\nAlice waves")
        );
        assert_eq!(
            content["formatted_body"],
            json!(
                "<strong>Forwarded from <a href=\"https://matrix.to/#/%40alice%3Aexample.org\">@alice:example.org</a></strong><br><blockquote><em><strong><a href=\"https://matrix.to/#/%40alice%3Aexample.org\">Alice</a></strong> waves</em></blockquote>"
            )
        );
    }

    #[test]
    fn content_only_objects_say_forwarded_message() {
        let object = object_without_origin("hi", Some("<b>hi</b>"));
        let content = text_content(&object, None, &[]).unwrap();
        assert_eq!(content["body"], json!("Forwarded message\nhi"));
        assert_eq!(
            content["formatted_body"],
            json!("<strong>Forwarded message</strong><br><blockquote><b>hi</b></blockquote>")
        );
    }

    #[test]
    fn captions_follow_extera() {
        let object = map(json!({
            "sender": "@a:s",
            "room_id": "!r:s",
            "event_id": "$e",
            "content": { "msgtype": "m.image", "body": "look", "filename": "cat.jpg" }
        }));
        let (plain, html) = caption(&object, &[]);
        assert_eq!(
            plain,
            "Forwarded from @a:s - view original message: https://matrix.to/#/!r%3As/%24e\nlook"
        );
        assert!(html.ends_with("</strong><br><blockquote>look</blockquote>"));
        let no_caption = map(json!({ "content": { "msgtype": "m.image", "body": "cat.jpg" } }));
        assert_eq!(
            caption(&no_caption, &[]),
            (
                "Forwarded message".to_owned(),
                "<strong>Forwarded message</strong>".to_owned()
            )
        );
    }

    #[test]
    fn show_text_applies_edits() {
        let mut object = object_without_origin("old", Some("<b>old</b>"));
        show_text(&mut object, "new", None);
        assert_eq!(
            Value::Object(object),
            json!({ "content": { "msgtype": "m.text", "body": "new" } })
        );
    }

    #[test]
    fn percent_encoding_round_trips() {
        assert_eq!(encode_component("!a:b.c"), "!a%3Ab.c");
        assert_eq!(encode_component("$ev/+="), "%24ev%2F%2B%3D");
        assert_eq!(
            decode_component("%24ev%2F%2B%3D").as_deref(),
            Some("$ev/+=")
        );
        assert_eq!(decode_component("!a%3ab").as_deref(), Some("!a:b"));
        assert_eq!(decode_component("50%").as_deref(), Some("50%"));
    }
}
