//! View-once photos, videos and voice messages.
//!
//! WhatsApp keeps their files from linked devices: the server sends a linked device only an
//! "unavailable, view once" placeholder (whatsapp-rust reports it as undecryptable, of type
//! `ViewOnce`), so such a message opens on the phone only. Should one arrive with its file (from
//! an older client), it can be opened here once: the app downloads it for viewing, and when the
//! viewer closes the core marks it opened, forgets its file and sends the sender the "opened"
//! (played) receipt WhatsApp expects.
//!
//! The app shows an openable one as media with `MediaInfo::view_once`; the rest as placeholders
//! (`MessageBody::Unsupported` of the event types below), which it words itself.

use tracing::warn;
use whatsapp_rust::{Jid, prelude::wa, wacore_binary::JidExt};

use super::{
    WhatsAppNetwork, convert,
    messages::{StoredBody, StoredMedia},
};
use estuary_base::{api::types::MessageBody, error::CoreError, networks::Network};

/// Someone else's view-once message whose file WhatsApp kept from this device.
pub(crate) const UNAVAILABLE: &str = "view_once_unavailable";
/// Someone else's view-once message, opened here.
pub(crate) const OPENED: &str = "view_once_opened";
/// A view-once message of the user's own, or one shown where it can't be opened (a quote).
pub(crate) const PHOTO: &str = "view_once_photo";
pub(crate) const VIDEO: &str = "view_once_video";
pub(crate) const VOICE: &str = "view_once_voice";
pub(crate) const MESSAGE: &str = "view_once";

/// The stored body of view-once message `base` (already unwrapped), `None` if it carries no
/// photo, video or voice message.
pub(crate) fn body(base: &wa::Message) -> Option<StoredBody> {
    let (kind, caption) = if let Some(m) = base.image_message.as_option() {
        (StoredMedia::Image, m.caption.clone())
    } else if let Some(m) = base
        .video_message
        .as_option()
        .or(base.ptv_message.as_option())
    {
        (StoredMedia::Video, m.caption.clone())
    } else if base.audio_message.is_set() {
        (StoredMedia::Audio, None)
    } else {
        return None;
    };
    Some(StoredBody::ViewOnce {
        kind: Some(kind),
        caption: caption.filter(|c| !c.trim().is_empty()),
        info: convert::media_info(base),
        opened: false,
        own: false,
    })
}

/// A view-once message WhatsApp kept from this device; `own` if the user sent it.
pub(crate) fn withheld(own: bool) -> StoredBody {
    StoredBody::ViewOnce {
        kind: None,
        caption: None,
        info: None,
        opened: false,
        own,
    }
}

/// `body` as stored for a message sent by the user if `from_me`.
pub(crate) fn mark_own(body: StoredBody, from_me: bool) -> StoredBody {
    match body {
        StoredBody::ViewOnce {
            kind,
            caption,
            info,
            opened,
            ..
        } if from_me => StoredBody::ViewOnce {
            kind,
            caption,
            info,
            opened,
            own: true,
        },
        body => body,
    }
}

/// The body to store for a photo or video the user sends (`body`), view once if `view_once`.
pub(crate) fn sent(view_once: bool, body: StoredBody) -> StoredBody {
    match body {
        StoredBody::Media {
            kind: kind @ (StoredMedia::Image | StoredMedia::Video),
            caption,
            info,
            ..
        } if view_once => StoredBody::ViewOnce {
            kind: Some(kind),
            caption,
            info,
            opened: false,
            own: true,
        },
        body => body,
    }
}

/// Makes the photo or video in `message` view once (WhatsApp's flag on the media; no preview
/// picture goes along).
pub(crate) fn make_view_once(message: &mut wa::Message) {
    if let Some(m) = message.image_message.as_option_mut() {
        m.view_once = Some(true);
        m.jpeg_thumbnail = None;
    }
    if let Some(m) = message.video_message.as_option_mut() {
        m.view_once = Some(true);
        m.jpeg_thumbnail = None;
    }
}

/// Plain text for a view-once message in a reply's quote.
pub(crate) fn label(kind: Option<StoredMedia>) -> &'static str {
    match kind {
        Some(StoredMedia::Image) => "View once photo",
        Some(StoredMedia::Video) => "View once video",
        Some(StoredMedia::Audio) => "View once voice message",
        _ => "View once message",
    }
}

/// The event type of the placeholder for a view-once message of `kind`.
fn kind_type(kind: Option<StoredMedia>) -> &'static str {
    match kind {
        Some(StoredMedia::Image) => PHOTO,
        Some(StoredMedia::Video) => VIDEO,
        Some(StoredMedia::Audio) => VOICE,
        _ => MESSAGE,
    }
}

/// The unified view of a stored view-once body; `at` (chat, message id) as for
/// [`convert::message_body`].
pub(crate) fn message_body(body: &StoredBody, at: Option<(&str, &str)>) -> MessageBody {
    let StoredBody::ViewOnce {
        kind,
        caption,
        info,
        opened,
        own,
    } = body
    else {
        return convert::message_body(body, at);
    };
    let event_type = match (kind, at) {
        // Openable: a photo or video of someone else's, with its file, not opened yet.
        (Some(kind @ (StoredMedia::Image | StoredMedia::Video)), Some(_)) if !opened && !own => {
            let media = StoredBody::Media {
                kind: *kind,
                caption: caption.clone(),
                info: info.clone(),
                mentions: Default::default(),
            };
            let mut shown = convert::message_body(&media, at);
            if let MessageBody::Media {
                media: Some(media), ..
            } = &mut shown
            {
                media.view_once = true;
                // No preview: it shows only once, in full.
                media.thumbnail = None;
            }
            return shown;
        }
        _ if *own => kind_type(*kind),
        _ if *opened => OPENED,
        // Where it can't be opened anyway (a quote, a pinned message): what it is.
        (Some(_), None) => kind_type(*kind),
        // Kept from this device, or a voice message (not playable here).
        _ => UNAVAILABLE,
    };
    MessageBody::Unsupported {
        event_type: event_type.to_owned(),
    }
}

/// The (chat, message id) of a media source (`MediaInfo::source`).
fn message_of(source: &str) -> Result<(&str, &str), CoreError> {
    match convert::parse_media_source(source) {
        Some((false, chat, id)) => Ok((chat, id)),
        _ => Err(CoreError::invalid_argument("bad media source")),
    }
}

impl WhatsAppNetwork {
    /// The file of someone else's view-once message (`source` from its `MediaInfo`), for its one
    /// viewing. Call [`Self::close_view_once`] when the viewer closes.
    pub async fn open_view_once(&self, source: &str) -> Result<Vec<u8>, CoreError> {
        let (chat, id) = message_of(source)?;
        let Some((body, ..)) = self.store.message_body(chat, id).await? else {
            return Err(CoreError::not_found("that message"));
        };
        if !matches!(
            body,
            StoredBody::ViewOnce {
                kind: Some(_),
                opened: false,
                own: false,
                ..
            }
        ) {
            return Err(CoreError::unsupported(
                "this view-once message can't be opened here",
            ));
        }
        self.load_media(source).await
    }

    /// The view-once message was seen: marks it opened, forgets its file and tells the sender.
    pub async fn close_view_once(&self, source: &str) -> Result<(), CoreError> {
        let (chat, id) = message_of(source)?;
        let Some((wire_chat, wire_sender)) = self.store.open_view_once(chat, id).await? else {
            return Ok(());
        };
        let Some(client) = self.client_opt() else {
            return Ok(());
        };
        let Ok(chat_jid) = wire_chat.parse::<Jid>() else {
            return Ok(());
        };
        // Groups name the sender; direct chats don't.
        let sender = chat_jid
            .is_group()
            .then(|| wire_sender.parse::<Jid>().ok())
            .flatten();
        if let Err(e) = client
            .mark_as_played(&chat_jid, sender.as_ref(), &[id])
            .await
        {
            warn!("cannot send a WhatsApp opened receipt: {e}");
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use whatsapp_rust::prelude::{MessageExt, MessageField};

    use super::*;

    fn photo(view_once: bool) -> wa::Message {
        whatsapp_rust::waproto::proto!(wa::Message {
            image_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ImageMessage {
                    caption: Some("look".into()),
                    mimetype: Some("image/jpeg".into()),
                    view_once: Some(view_once),
                    ..Default::default()
                }
            )),
            ..Default::default()
        })
    }

    #[test]
    fn view_once_messages_are_recognised() {
        // The inline flag and the old wrapper.
        let wrapped = whatsapp_rust::waproto::proto!(wa::Message {
            view_once_message_v2: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::FutureProofMessage {
                    message: MessageField::some(photo(false)),
                }
            )),
            ..Default::default()
        });
        for message in [photo(true), wrapped] {
            let body = convert::body(&message).unwrap();
            let StoredBody::ViewOnce {
                kind,
                caption,
                info,
                opened,
                own,
            } = &body
            else {
                panic!("not view once: {body:?}");
            };
            assert_eq!(*kind, Some(StoredMedia::Image));
            assert_eq!(caption.as_deref(), Some("look"));
            assert_eq!(
                info.as_ref().and_then(|i| i.mimetype.as_deref()),
                Some("image/jpeg")
            );
            assert!(!opened && !own);
            assert!(convert::media_reference(&message, &body).is_some());
        }
        assert!(matches!(
            convert::body(&photo(false)),
            Some(StoredBody::Media { .. })
        ));
        assert!(photo(true).is_view_once());
    }

    #[test]
    fn shown_as_openable_media_or_placeholders() {
        let at = Some(("chat", "id"));
        let body = convert::body(&photo(true)).unwrap();
        let MessageBody::Media {
            media: Some(media),
            caption,
            ..
        } = message_body(&body, at)
        else {
            panic!("not media");
        };
        assert!(media.view_once);
        assert!(media.thumbnail.is_none());
        assert_eq!(caption, "look");

        let placeholder = |body: &StoredBody, at| match message_body(body, at) {
            MessageBody::Unsupported { event_type } => event_type,
            other => panic!("not a placeholder: {other:?}"),
        };
        assert_eq!(placeholder(&body, None), PHOTO);
        assert_eq!(placeholder(&mark_own(body.clone(), true), at), PHOTO);
        assert_eq!(placeholder(&withheld(false), at), UNAVAILABLE);
        assert_eq!(placeholder(&withheld(true), at), MESSAGE);
        let StoredBody::ViewOnce {
            kind,
            caption,
            info,
            ..
        } = body
        else {
            unreachable!()
        };
        let opened = StoredBody::ViewOnce {
            kind,
            caption,
            info,
            opened: true,
            own: false,
        };
        assert_eq!(placeholder(&opened, at), OPENED);
        assert_eq!(convert::quote_text(&opened), "View once photo");
    }
}
