//! Whether an incoming message mentions the user, for notifications (replies to the user's
//! messages count too; see `ingest`).

use whatsapp_rust::{
    Jid,
    prelude::{MessageExt, wa},
};

use super::{WhatsAppNetwork, rich};

/// The user parts (phone number or LID) of the people `message` mentions.
pub(crate) fn mentioned_users(message: &wa::Message) -> Vec<String> {
    rich::context_info(message.get_base_message())
        .map(|context| {
            context
                .mentioned_jid
                .iter()
                .filter_map(|jid| jid.parse::<Jid>().ok())
                .map(|jid| jid.user.to_string())
                .collect()
        })
        .unwrap_or_default()
}

impl WhatsAppNetwork {
    /// `message` mentions the user, by phone number or LID.
    pub(super) fn mentions_me(&self, message: &wa::Message) -> bool {
        let mentioned = mentioned_users(message);
        if mentioned.is_empty() {
            return false;
        }
        let Some(client) = self.client_opt() else {
            return false;
        };
        [client.pn(), client.lid()]
            .into_iter()
            .flatten()
            .any(|own| {
                mentioned
                    .iter()
                    .any(|user| user.as_str() == own.user.as_str())
            })
    }
}

#[cfg(test)]
mod tests {
    use whatsapp_rust::prelude::{MessageBuilderExt, MessageField};

    use super::*;

    #[test]
    fn mentions_in_text_and_captions() {
        let context = wa::ContextInfo {
            mentioned_jid: vec![
                "15551234567@s.whatsapp.net".into(),
                "100000012345678@lid".into(),
                "not a jid".into(),
            ],
            ..Default::default()
        };
        let text = wa::Message {
            extended_text_message: MessageField::some(wa::message::ExtendedTextMessage {
                text: Some("@15551234567 hi".into()),
                context_info: MessageField::some(context.clone()),
                ..Default::default()
            }),
            ..Default::default()
        };
        let photo = wa::Message {
            ephemeral_message: MessageField::some(wa::message::FutureProofMessage {
                message: MessageField::some(wa::Message {
                    image_message: MessageField::some(wa::message::ImageMessage {
                        context_info: MessageField::some(context),
                        ..Default::default()
                    }),
                    ..Default::default()
                }),
            }),
            ..Default::default()
        };
        for message in [text, photo] {
            let users = mentioned_users(&message);
            assert!(users.contains(&"15551234567".to_owned()), "{users:?}");
            assert!(users.contains(&"100000012345678".to_owned()));
        }
        assert!(mentioned_users(&wa::Message::text("hi")).is_empty());
    }
}
