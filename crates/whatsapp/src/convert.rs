//! Conversions between whatsapp-rust's wire types and our stored / unified types.

#[cfg(test)]
use whatsapp_rust::prelude::MessageField;
use whatsapp_rust::{
    Jid, Server,
    prelude::{MessageExt, wa},
    wacore_binary::JidExt,
};

use super::messages::{
    StoredBody, StoredContact, StoredLinkPreview, StoredMedia, StoredMediaInfo, StoredMentions,
};
use estuary_base::api::types::{MediaInfo, MediaKind, MessageBody, PollAnswer, PollInfo};

/// Separates the parts of a WhatsApp media source: `[t␟]chat␟id`.
const SEP: char = '\u{1f}';

/// `(thumbnail, chat, id)` of a media source from [`message_body`].
pub(crate) fn parse_media_source(source: &str) -> Option<(bool, &str, &str)> {
    let (thumbnail, rest) = match source.strip_prefix('t').and_then(|r| r.strip_prefix(SEP)) {
        Some(rest) => (true, rest),
        None => (false, source),
    };
    let (chat, id) = rest.split_once(SEP)?;
    Some((thumbnail, chat, id))
}

/// The media source of message `id` in `chat`, as [`message_body`] gives it.
pub(crate) fn media_source(chat: &str, id: &str) -> String {
    format!("{chat}{SEP}{id}")
}

/// File details of the media in `message`.
pub(crate) fn media_info(message: &wa::Message) -> Option<StoredMediaInfo> {
    let base = message.get_base_message();
    let has = |t: &Option<Vec<u8>>| t.as_ref().is_some_and(|t| !t.is_empty());
    if let Some(m) = base.image_message.as_option() {
        return Some(StoredMediaInfo {
            mimetype: m.mimetype.clone(),
            size: m.file_length,
            width: m.width,
            height: m.height,
            thumbnail: has(&m.jpeg_thumbnail),
            ..Default::default()
        });
    }
    // A round video note is a video sent as `ptvMessage`.
    if let Some((m, round)) = base
        .video_message
        .as_option()
        .map(|m| (m, false))
        .or(base.ptv_message.as_option().map(|m| (m, true)))
    {
        return Some(StoredMediaInfo {
            mimetype: m.mimetype.clone(),
            size: m.file_length,
            width: m.width,
            height: m.height,
            seconds: m.seconds,
            thumbnail: has(&m.jpeg_thumbnail),
            round,
            gif: !round && m.gif_playback.unwrap_or(false),
            ..Default::default()
        });
    }
    if let Some(m) = base.audio_message.as_option() {
        return Some(StoredMediaInfo {
            mimetype: m.mimetype.clone(),
            size: m.file_length,
            seconds: m.seconds,
            voice: m.ptt.unwrap_or(false),
            waveform: m.waveform.clone().unwrap_or_default(),
            ..Default::default()
        });
    }
    if let Some(m) = base.document_message.as_option() {
        return Some(StoredMediaInfo {
            mimetype: m.mimetype.clone(),
            file_name: m.file_name.clone().or(m.title.clone()),
            size: m.file_length,
            thumbnail: has(&m.jpeg_thumbnail),
            ..Default::default()
        });
    }
    if let Some(m) = base.sticker_message.as_option() {
        return Some(StoredMediaInfo {
            mimetype: m.mimetype.clone(),
            size: m.file_length,
            width: m.width,
            height: m.height,
            ..Default::default()
        });
    }
    None
}

/// What an incoming message means for our store.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Incoming {
    /// A message to show.
    New(StoredBody),
    /// The sender edited their message `target`.
    Edit { target: String, body: StoredBody },
    /// The sender deleted their message `target` for everyone.
    Revoke { target: String },
    /// The sender pinned or unpinned message `target` for everyone.
    Pin { target: String, pinned: bool },
    /// The sender voted in poll `poll` (encrypted with the poll's secret).
    PollVote {
        poll: String,
        enc_payload: Vec<u8>,
        enc_iv: Vec<u8>,
    },
    /// The sender reacted to `target` (an empty `emoji` takes the reaction back).
    React { target: String, emoji: String },
    /// The chat's disappearing-messages timer was set to `seconds` (0: off) at `at_ms` (Unix
    /// ms, 0 if unknown).
    Timer { seconds: u32, at_ms: i64 },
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
            (Some(Type::EPHEMERAL_SETTING), _) => Incoming::Timer {
                seconds: protocol.ephemeral_expiration.unwrap_or(0),
                at_ms: protocol
                    .ephemeral_setting_timestamp
                    .unwrap_or(0)
                    .saturating_mul(1000),
            },
            _ => Incoming::Ignore,
        };
    }
    if let Some(pin) = base.pin_in_chat_message.as_option()
        && let Some(target) = pin.key.as_option().and_then(|key| key.id.clone())
    {
        use wa::message::pin_in_chat_message::Type;
        return Incoming::Pin {
            target,
            pinned: matches!(pin.r#type, Some(Type::PinForAll)),
        };
    }
    if let Some(update) = base.poll_update_message.as_option()
        && let Some(poll) = update
            .poll_creation_message_key
            .as_option()
            .and_then(|key| key.id.clone())
        && let Some(vote) = update.vote.as_option()
    {
        return Incoming::PollVote {
            poll,
            enc_payload: vote.enc_payload.clone().unwrap_or_default(),
            enc_iv: vote.enc_iv.clone().unwrap_or_default(),
        };
    }
    if let Some(reaction) = base.reaction_message.as_option()
        && let Some(target) = reaction
            .key
            .as_option()
            .and_then(|key| key.id.clone())
            .filter(|id| !id.is_empty())
    {
        return Incoming::React {
            target,
            emoji: reaction.text.clone().unwrap_or_default(),
        };
    }
    // The whole message: view-once wrappers matter.
    match body(message) {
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

/// The quote of a reply. Replies are text, media and other messages carrying a context (button
/// and list answers quote the message they answer).
pub(crate) fn quote(message: &wa::Message) -> Option<Quote> {
    let context = super::rich::context_info(message.get_base_message())?;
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
        StoredBody::Text { text, .. } => text.clone(),
        StoredBody::Media { caption, kind, .. } => caption.clone().unwrap_or_else(|| {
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
        StoredBody::Poll { question, .. } => question.clone(),
        StoredBody::Location { name, address, .. } => name
            .clone()
            .or_else(|| address.clone())
            .unwrap_or_else(|| "Location".to_owned()),
        StoredBody::Contacts { contacts } => contacts
            .first()
            .and_then(|c| c.name.clone())
            .map_or_else(|| "Contact".to_owned(), |n| format!("Contact: {n}")),
        StoredBody::ViewOnce { kind, .. } => super::view_once::label(*kind).to_owned(),
        StoredBody::Pending
        | StoredBody::Revoked
        | StoredBody::Unsupported { .. }
        | StoredBody::Group { .. }
        | StoredBody::Call { .. } => String::new(),
    }
}

/// The link preview the sender attached to a text message.
fn link_preview(base: &wa::Message) -> Option<StoredLinkPreview> {
    let m = base.extended_text_message.as_option()?;
    let url = m.matched_text.clone().filter(|u| !u.is_empty())?;
    let title = m.title.clone().filter(|t| !t.trim().is_empty());
    let description = m.description.clone().filter(|d| !d.trim().is_empty());
    (title.is_some() || description.is_some()).then(|| StoredLinkPreview {
        url,
        title,
        description,
        thumbnail: m.jpeg_thumbnail.clone().filter(|t| !t.is_empty()),
    })
}

/// The displayable content of a message, or `None` for messages that are not shown on their own
/// (reactions, poll votes, key shares, …).
pub(crate) fn body(message: &wa::Message) -> Option<StoredBody> {
    let base = message.get_base_message();
    // A message mentioning a group comes wrapped (for clients that can't show that).
    if let Some(inner) = base
        .group_mentioned_message
        .as_option()
        .and_then(|wrapper| wrapper.message.as_option())
    {
        return body(inner);
    }
    if message.is_view_once()
        && let Some(body) = super::view_once::body(base)
    {
        return Some(body);
    }
    let mentions = super::mentions::stored(super::rich::context_info(base));
    if let Some(text) = base.text_content() {
        return Some(StoredBody::Text {
            text: text.to_owned(),
            preview: link_preview(base),
            mentions,
        });
    }
    let info = media_info(message);
    let media = |kind, caption: Option<&String>| {
        let caption = caption.filter(|c| !c.is_empty()).cloned();
        Some(StoredBody::Media {
            kind,
            mentions: if caption.is_some() {
                mentions.clone()
            } else {
                StoredMentions::default()
            },
            caption,
            info: info.clone(),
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
        return media(StoredMedia::Document, m.caption.as_ref());
    }
    if base.sticker_message.is_set() || base.lottie_sticker_message.is_set() {
        return media(StoredMedia::Sticker, None);
    }
    if let Some(m) = base.location_message.as_option() {
        if let (Some(latitude), Some(longitude)) = (m.degrees_latitude, m.degrees_longitude) {
            return Some(StoredBody::Location {
                latitude,
                longitude,
                name: m.name.clone().filter(|s| !s.trim().is_empty()),
                address: m.address.clone().filter(|s| !s.trim().is_empty()),
                live: false,
            });
        }
        return media(
            StoredMedia::Location,
            m.name.as_ref().or(m.address.as_ref()),
        );
    }
    if let Some(m) = base.live_location_message.as_option() {
        if let (Some(latitude), Some(longitude)) = (m.degrees_latitude, m.degrees_longitude) {
            return Some(StoredBody::Location {
                latitude,
                longitude,
                name: m.caption.clone().filter(|s| !s.trim().is_empty()),
                address: None,
                live: true,
            });
        }
        return media(StoredMedia::Location, None);
    }
    if let Some(m) = base.contact_message.as_option() {
        if let Some(vcard) = m.vcard.clone() {
            return Some(StoredBody::Contacts {
                contacts: vec![StoredContact {
                    name: m.display_name.clone(),
                    vcard,
                }],
            });
        }
        return media(StoredMedia::Contact, m.display_name.as_ref());
    }
    if let Some(m) = base.contacts_array_message.as_option() {
        let contacts: Vec<StoredContact> = m
            .contacts
            .iter()
            .filter_map(|c| {
                Some(StoredContact {
                    name: c.display_name.clone(),
                    vcard: c.vcard.clone()?,
                })
            })
            .collect();
        if !contacts.is_empty() {
            return Some(StoredBody::Contacts { contacts });
        }
        return media(StoredMedia::Contact, m.display_name.as_ref());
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
                options: poll
                    .options
                    .iter()
                    .filter_map(|o| o.option_name.clone())
                    .collect(),
                max_selections: poll.selectable_options_count.unwrap_or(0),
            });
        }
    }
    // Payments (UPI): requests, sent payments and split bills, as formatted text.
    if let Some(text) = super::payments::text(base) {
        return Some(StoredBody::Text {
            text,
            preview: None,
            mentions,
        });
    }
    // Business, interactive and event messages, as formatted text.
    if let Some(text) = super::rich::text(base) {
        return Some(StoredBody::Text {
            text,
            preview: None,
            mentions,
        });
    }
    // Known kinds we can't show yet get a placeholder. Everything else (reactions, poll votes,
    // key shares, pins, bare metadata, kinds newer than this code) is not a message of its own.
    unsupported_kind(base).map(|kind| StoredBody::Unsupported {
        kind: kind.to_owned(),
    })
}

fn unsupported_kind(message: &wa::Message) -> Option<&'static str> {
    // Albums aren't here: WhatsApp sends an album's photos as messages of their own, after a
    // header that has nothing to show.
    let checks: [(&str, bool); 8] = [
        ("call", message.call.is_set()),
        ("group_invite", message.group_invite_message.is_set()),
        ("event", message.event_message.is_set()),
        ("buttons", message.buttons_message.is_set()),
        ("list", message.list_message.is_set()),
        ("template", message.template_message.is_set()),
        ("product", message.product_message.is_set()),
        ("order", message.order_message.is_set()),
    ];
    checks.iter().find(|(_, set)| *set).map(|(name, _)| *name)
}

/// The unified view of a stored body; `at` (chat, message id) makes its file downloadable.
pub(crate) fn message_body(body: &StoredBody, at: Option<(&str, &str)>) -> MessageBody {
    match body {
        StoredBody::Text { text, .. } => MessageBody::Text {
            text: text.clone(),
            html: super::markup::to_html(text),
        },
        StoredBody::Media {
            kind,
            caption,
            info,
            ..
        } => MessageBody::Media {
            media: at
                .filter(|_| !matches!(kind, StoredMedia::Location | StoredMedia::Contact))
                .map(|(chat, id)| {
                    let info = info.clone().unwrap_or_default();
                    MediaInfo {
                        source: format!("{chat}{SEP}{id}"),
                        thumbnail: info.thumbnail.then(|| format!("t{SEP}{chat}{SEP}{id}")),
                        mimetype: info.mimetype,
                        filename: info.file_name,
                        size: info.size,
                        width: info.width,
                        height: info.height,
                        duration_ms: info.seconds.map(|s| u64::from(s) * 1000),
                        is_voice: info.voice,
                        waveform: info
                            .waveform
                            .iter()
                            .map(|&v| f32::from(v.min(100)) / 100.0)
                            .collect(),
                        is_round: info.round,
                        is_gif: info.gif,
                        view_once: false,
                    }
                }),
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
        StoredBody::Poll {
            question,
            options,
            max_selections,
        } => MessageBody::Poll {
            question: question.clone(),
            poll: (!options.is_empty()).then(|| PollInfo {
                answers: options
                    .iter()
                    .map(|o| PollAnswer {
                        id: o.clone(),
                        text: o.clone(),
                        votes: 0,
                        is_own_vote: false,
                        voters: Vec::new(),
                    })
                    .collect(),
                // 0 means "any number" on WhatsApp.
                max_selections: if *max_selections == 0 {
                    u32::try_from(options.len()).unwrap_or(1)
                } else {
                    *max_selections
                },
                disclosed: true,
                voters: 0,
                ended: false,
                can_end: false,
            }),
        },
        StoredBody::Pending => MessageBody::UnableToDecrypt,
        StoredBody::Location {
            latitude,
            longitude,
            name,
            address,
            live,
        } => MessageBody::Location {
            // WhatsApp's live locations update on the phone only: 0 = live, end unknown.
            live_until_ms: live.then_some(0),
            latitude: *latitude,
            longitude: *longitude,
            description: match (name, address) {
                (Some(name), Some(address)) => Some(format!("{name}\n{address}")),
                (name, address) => name.clone().or_else(|| address.clone()),
            },
        },
        StoredBody::Contacts { contacts } => MessageBody::Contact {
            contacts: contacts
                .iter()
                .map(|c| estuary_base::vcard::parse(&c.vcard, c.name.as_deref()))
                .collect(),
        },
        StoredBody::ViewOnce { .. } => super::view_once::message_body(body, at),
        StoredBody::Revoked => MessageBody::Redacted,
        StoredBody::Unsupported { kind } => MessageBody::Unsupported {
            event_type: kind.clone(),
        },
        // Shown as room events (timeline), never as a message.
        StoredBody::Group { .. } => MessageBody::Unsupported {
            event_type: "group".to_owned(),
        },
        StoredBody::Call { .. } => MessageBody::Unsupported {
            event_type: "call".to_owned(),
        },
    }
}

/// The message to keep for downloading its media later (the media key, direct path and hashes
/// live in it; URLs expire, these don't). `None` for messages without a file.
pub(crate) fn media_reference(message: &wa::Message, body: &StoredBody) -> Option<Vec<u8>> {
    use whatsapp_rust::protobuf::Message as _;
    match body {
        StoredBody::Media { kind, .. }
            if !matches!(kind, StoredMedia::Location | StoredMedia::Contact) =>
        {
            Some(message.get_base_message().encode_to_vec())
        }
        // View once: the file, for its one viewing (forgotten once opened).
        StoredBody::ViewOnce { kind: Some(_), .. } => {
            Some(message.get_base_message().encode_to_vec())
        }
        // Polls: the whole message, for the secret that votes are encrypted with.
        StoredBody::Poll { .. } => Some(message.encode_to_vec()),
        _ => None,
    }
}

/// Chats we show: direct chats and groups. Status updates, broadcast lists, channels
/// (newsletters) and bots are left out for now.
pub(crate) fn is_supported_chat(jid: &Jid) -> bool {
    matches!(jid.server, Server::Pn | Server::Lid | Server::Group)
        && !jid.is_status_broadcast()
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
        let text = whatsapp_rust::waproto::proto!(wa::Message {
            conversation: Some("hi".into()),
            ..Default::default()
        });
        assert_eq!(
            incoming(&text),
            Incoming::New(StoredBody::Text {
                text: "hi".into(),
                preview: None,
                mentions: Default::default(),
            })
        );

        let revoke = whatsapp_rust::waproto::proto!(wa::Message {
            protocol_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ProtocolMessage {
                    r#type: Some(wa::message::protocol_message::Type::REVOKE),
                    key: MessageField::some(whatsapp_rust::waproto::proto!(wa::MessageKey {
                        id: Some("X".into()),
                        ..Default::default()
                    })),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(incoming(&revoke), Incoming::Revoke { target: "X".into() });

        let reaction = whatsapp_rust::waproto::proto!(wa::Message {
            reaction_message: MessageField::some(Default::default()),
            ..Default::default()
        });
        assert_eq!(incoming(&reaction), Incoming::Ignore);
    }

    #[test]
    fn marks_video_notes_and_gifs() {
        let video = |gif: Option<bool>| {
            whatsapp_rust::waproto::proto!(wa::message::VideoMessage {
                mimetype: Some("video/mp4".into()),
                gif_playback: gif,
                ..Default::default()
            })
        };
        let note = whatsapp_rust::waproto::proto!(wa::Message {
            ptv_message: MessageField::some(video(None)),
            ..Default::default()
        });
        let info = media_info(&note).unwrap();
        assert!(info.round && !info.gif);
        let gif = whatsapp_rust::waproto::proto!(wa::Message {
            video_message: MessageField::some(video(Some(true))),
            ..Default::default()
        });
        let info = media_info(&gif).unwrap();
        assert!(info.gif && !info.round);
        let plain = whatsapp_rust::waproto::proto!(wa::Message {
            video_message: MessageField::some(video(Some(false))),
            ..Default::default()
        });
        let info = media_info(&plain).unwrap();
        assert!(!info.gif && !info.round);

        let source = media_source("chat", "id");
        assert_eq!(parse_media_source(&source), Some((false, "chat", "id")));
        let MessageBody::Media { media, kind, .. } = message_body(
            &StoredBody::Media {
                kind: StoredMedia::Video,
                caption: None,
                info: media_info(&note),
                mentions: Default::default(),
            },
            Some(("chat", "id")),
        ) else {
            panic!("not media");
        };
        assert_eq!(kind, MediaKind::Video);
        let media = media.unwrap();
        assert!(media.is_round && !media.is_gif);
        assert_eq!(media.source, source);
    }
}
