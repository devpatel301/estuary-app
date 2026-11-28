//! Conversions between whatsapp-rust's wire types and our stored / unified types.

#[cfg(test)]
use whatsapp_rust::prelude::MessageField;
use whatsapp_rust::{
    Jid, Server,
    prelude::{MessageExt, wa},
    wacore_binary::JidExt,
};

use super::messages::{StoredBody, StoredMedia};
use crate::api::types::{MediaKind, MessageBody};

/// What an incoming message means for our store.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Incoming {
    /// A message to show.
    New(StoredBody),
    /// The sender edited their message `target`.
    Edit { target: String, body: StoredBody },
    /// The sender deleted their message `target` for everyone.
    Revoke { target: String },
    /// Reactions, receipts in disguise, key distribution, history sync notices, …
    Ignore,
}

/// Classifies a decrypted message.
pub(crate) fn incoming(message: &wa::Message) -> Incoming {
    let base = message.get_base_message();
    if let Some(protocol) = base.protocol_message.as_option() {
        use wa::message::protocol_message::Type;
        let target = protocol
            .key
            .as_option()
            .and_then(|key| key.id.clone())
            .filter(|id| !id.is_empty());
        return match (protocol.r#type, target) {
            (Some(Type::REVOKE), Some(target)) => Incoming::Revoke { target },
            (Some(Type::MESSAGE_EDIT), Some(target)) => match protocol.edited_message.as_option() {
                Some(edited) => match body(edited) {
                    Some(body) => Incoming::Edit { target, body },
                    None => Incoming::Ignore,
                },
                None => Incoming::Ignore,
            },
            _ => Incoming::Ignore,
        };
    }
    match body(base) {
        Some(body) => Incoming::New(body),
        None => Incoming::Ignore,
    }
}

/// The message an incoming message replies to, as it quotes it.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Quote {
    pub(crate) id: String,
    /// The quoted message's sender (a JID as WhatsApp addressed them).
    pub(crate) participant: Option<String>,
    pub(crate) body: Option<StoredBody>,
}

/// The quote of a reply. Replies are extended text or media messages carrying a context.
pub(crate) fn quote(message: &wa::Message) -> Option<Quote> {
    let base = message.get_base_message();
    let context = [
        base.extended_text_message
            .as_option()
            .and_then(|m| m.context_info.as_option()),
        base.image_message
            .as_option()
            .and_then(|m| m.context_info.as_option()),
        base.video_message
            .as_option()
            .and_then(|m| m.context_info.as_option()),
        base.audio_message
            .as_option()
            .and_then(|m| m.context_info.as_option()),
        base.document_message
            .as_option()
            .and_then(|m| m.context_info.as_option()),
        base.sticker_message
            .as_option()
            .and_then(|m| m.context_info.as_option()),
    ]
    .into_iter()
    .flatten()
    .next()?;
    let id = context.stanza_id.clone().filter(|id| !id.is_empty())?;
    Some(Quote {
        id,
        participant: context.participant.clone().filter(|p| !p.is_empty()),
        body: context.quoted_message.as_option().and_then(body),
    })
}

/// Plain text standing for `body` inside a reply's quote.
pub(crate) fn quote_text(body: &StoredBody) -> String {
    match body {
        StoredBody::Text { text } => text.clone(),
        StoredBody::Media { caption, kind } => caption.clone().unwrap_or_else(|| {
            match kind {
                StoredMedia::Image => "Photo",
                StoredMedia::Video => "Video",
                StoredMedia::Audio => "Audio",
                StoredMedia::Document => "Document",
                StoredMedia::Sticker => "Sticker",
                StoredMedia::Location => "Location",
                StoredMedia::Contact => "Contact",
            }
            .to_owned()
        }),
        StoredBody::Poll { question } => question.clone(),
        StoredBody::Pending | StoredBody::Revoked | StoredBody::Unsupported { .. } => String::new(),
    }
}

/// The displayable content of a message, or `None` for messages that are not shown on their own
/// (reactions, poll votes, key shares, …).
pub(crate) fn body(message: &wa::Message) -> Option<StoredBody> {
    let base = message.get_base_message();
    if let Some(text) = base.text_content() {
        return Some(StoredBody::Text {
            text: text.to_owned(),
        });
    }
    let media = |kind, caption: Option<&String>| {
        Some(StoredBody::Media {
            kind,
            caption: caption.filter(|c| !c.is_empty()).cloned(),
        })
    };
    if let Some(m) = base.image_message.as_option() {
        return media(StoredMedia::Image, m.caption.as_ref());
    }
    if let Some(m) = base.video_message.as_option() {
        return media(StoredMedia::Video, m.caption.as_ref());
    }
    if let Some(m) = base.ptv_message.as_option() {
        return media(StoredMedia::Video, m.caption.as_ref());
    }
    if base.audio_message.is_set() {
        return media(StoredMedia::Audio, None);
    }
    if let Some(m) = base.document_message.as_option() {
        return media(
            StoredMedia::Document,
            m.caption
                .as_ref()
                .or(m.file_name.as_ref())
                .or(m.title.as_ref()),
        );
    }
    if base.sticker_message.is_set() || base.lottie_sticker_message.is_set() {
        return media(StoredMedia::Sticker, None);
    }
    if let Some(m) = base.location_message.as_option() {
        return media(
            StoredMedia::Location,
            m.name.as_ref().or(m.address.as_ref()),
        );
    }
    if base.live_location_message.is_set() {
        return media(StoredMedia::Location, None);
    }
    if let Some(m) = base.contact_message.as_option() {
        return media(StoredMedia::Contact, m.display_name.as_ref());
    }
    if base.contacts_array_message.is_set() {
        return media(StoredMedia::Contact, None);
    }
    for poll in [
        &base.poll_creation_message,
        &base.poll_creation_message_v2,
        &base.poll_creation_message_v3,
        &base.poll_creation_message_v5,
    ] {
        if let Some(poll) = poll.as_option() {
            return Some(StoredBody::Poll {
                question: poll.name.clone().unwrap_or_default(),
            });
        }
    }
    // Known kinds we can't show yet get a placeholder. Everything else (reactions, poll votes,
    // key shares, pins, bare metadata, kinds newer than this code) is not a message of its own.
    unsupported_kind(base).map(|kind| StoredBody::Unsupported {
        kind: kind.to_owned(),
    })
}

fn unsupported_kind(message: &wa::Message) -> Option<&'static str> {
    let checks: [(&str, bool); 9] = [
        ("call", message.call.is_set()),
        ("group_invite", message.group_invite_message.is_set()),
        ("event", message.event_message.is_set()),
        ("buttons", message.buttons_message.is_set()),
        ("list", message.list_message.is_set()),
        ("template", message.template_message.is_set()),
        ("product", message.product_message.is_set()),
        ("order", message.order_message.is_set()),
        ("album", message.album_message.is_set()),
    ];
    checks.iter().find(|(_, set)| *set).map(|(name, _)| *name)
}

/// The unified view of a stored body.
pub(crate) fn message_body(body: &StoredBody) -> MessageBody {
    match body {
        StoredBody::Text { text } => MessageBody::Text { text: text.clone() },
        StoredBody::Media { kind, caption } => MessageBody::Media {
            kind: match kind {
                StoredMedia::Image => MediaKind::Image,
                StoredMedia::Video => MediaKind::Video,
                StoredMedia::Audio => MediaKind::Audio,
                StoredMedia::Document | StoredMedia::Contact => MediaKind::File,
                StoredMedia::Sticker => MediaKind::Sticker,
                StoredMedia::Location => MediaKind::Location,
            },
            caption: caption.clone().unwrap_or_default(),
        },
        StoredBody::Poll { question } => MessageBody::Poll {
            question: question.clone(),
        },
        StoredBody::Pending => MessageBody::UnableToDecrypt,
        StoredBody::Revoked => MessageBody::Redacted,
        StoredBody::Unsupported { kind } => MessageBody::Unsupported {
            event_type: kind.clone(),
        },
    }
}

/// The message to keep for downloading its media later (the media key, direct path and hashes
/// live in it; URLs expire, these don't). `None` for messages without a file.
pub(crate) fn media_reference(message: &wa::Message, body: &StoredBody) -> Option<Vec<u8>> {
    use whatsapp_rust::buffa::Message as _;
    match body {
        StoredBody::Media { kind, .. }
            if !matches!(kind, StoredMedia::Location | StoredMedia::Contact) =>
        {
            Some(message.get_base_message().encode_to_vec())
        }
        _ => None,
    }
}

/// Chats we show: direct chats and groups. Status updates, broadcast lists, channels
/// (newsletters) and bots are left out for now.
pub(crate) fn is_supported_chat(jid: &Jid) -> bool {
    matches!(
        jid.server,
        Server::Pn | Server::Lid | Server::Group | Server::Legacy
    ) && !jid.is_status_broadcast()
        && !jid.is_psa()
}

/// `+15551234567` for a phone-number JID, else the user part.
pub(crate) fn phone_label(jid: &Jid) -> String {
    if jid.server.is_pn_family() {
        format!("+{}", jid.user)
    } else {
        jid.user.to_string()
    }
}

/// Parses what the user typed to start a chat: a phone number in international format (any
/// punctuation), or a `wa.me/<number>` link. Returns the digits.
pub(crate) fn parse_phone_number(input: &str) -> Option<String> {
    let input = input.trim();
    let number = input
        .strip_prefix("https://")
        .or_else(|| input.strip_prefix("http://"))
        .unwrap_or(input);
    let number = number
        .strip_prefix("wa.me/")
        .or_else(|| number.strip_prefix("api.whatsapp.com/send?phone="))
        .unwrap_or(number);
    let number = number.split(['?', '&', '/']).next().unwrap_or(number);
    if number
        .chars()
        .any(|c| !(c.is_ascii_digit() || " +-().".contains(c)))
    {
        return None;
    }
    let digits: String = number.chars().filter(char::is_ascii_digit).collect();
    // E.164: up to 15 digits; country codes never start with 0.
    (7..=15)
        .contains(&digits.len())
        .then_some(digits)
        .filter(|d| !d.starts_with('0'))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn phone_numbers() {
        assert_eq!(
            parse_phone_number("+1 (555) 123-4567").as_deref(),
            Some("15551234567")
        );
        assert_eq!(
            parse_phone_number("https://wa.me/4915112345678?text=hi").as_deref(),
            Some("4915112345678")
        );
        assert_eq!(parse_phone_number("0151 1234567"), None);
        assert_eq!(parse_phone_number("12345"), None);
        assert_eq!(parse_phone_number("@alice:matrix.org"), None);
    }

    #[test]
    fn classifies_messages() {
        let text = wa::Message {
            conversation: Some("hi".into()),
            ..Default::default()
        };
        assert_eq!(
            incoming(&text),
            Incoming::New(StoredBody::Text { text: "hi".into() })
        );

        let revoke = wa::Message {
            protocol_message: MessageField::some(wa::message::ProtocolMessage {
                r#type: Some(wa::message::protocol_message::Type::REVOKE),
                key: MessageField::some(wa::MessageKey {
                    id: Some("X".into()),
                    ..Default::default()
                }),
                ..Default::default()
            }),
            ..Default::default()
        };
        assert_eq!(incoming(&revoke), Incoming::Revoke { target: "X".into() });

        let reaction = wa::Message {
            reaction_message: MessageField::some(Default::default()),
            ..Default::default()
        };
        assert_eq!(incoming(&reaction), Incoming::Ignore);
    }
}
