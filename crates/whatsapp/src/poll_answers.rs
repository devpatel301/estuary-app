//! WhatsApp's newer poll options: creating a poll that lets everyone add answers or closes at a
//! set time, and adding an answer to one.
//!
//! whatsapp-rust creates polls the way WhatsApp Web does, without the newer "let others add
//! answers" option, and has nothing to add an answer with; both are built here. An added answer
//! is a `secretEncryptedMessage` of type `POLL_ADD_OPTION` aimed at the poll: a message holding
//! a `pollAddOptionMessage`, encrypted with the poll's secret like an edit is (the library's
//! "Poll Add Option" use-case key, no associated data). Receiving one is the library's: it
//! decrypts it before `convert` sees it.

use estuary_base::error::CoreError;
use whatsapp_rust::{
    Jid,
    prelude::{MessageField, wa},
    protobuf::Message as _,
    wacore::{
        poll::compute_option_hash,
        secret_enc_addon::{AddonContext, ModificationType, encrypt_addon},
    },
    wacore_binary::JidExt,
};

/// Bytes in a message secret.
const SECRET_SIZE: usize = 32;

/// A fresh secret for a poll (voters' and adders' messages are encrypted with keys from it).
pub(crate) fn new_secret() -> Result<[u8; SECRET_SIZE], CoreError> {
    let mut secret = [0u8; SECRET_SIZE];
    getrandom::fill(&mut secret).map_err(|e| CoreError::Task {
        reason: format!("no randomness for the poll's secret: {e}"),
    })?;
    Ok(secret)
}

/// A poll with `secret` and WhatsApp's newer options: as whatsapp-rust builds one (WhatsApp Web's
/// form: version 3 for one answer, the first version for several), plus everyone may add answers
/// (`allow_add`) and voting closes at `ends_at_ms` (milliseconds: in seconds, phones showed the
/// poll as closed at once). Not version 6, though phones send that: whatsapp-rust 0.8 doesn't
/// count version 6 as a poll when it labels the outgoing message, and phones didn't show it.
pub(crate) fn poll_with_options(
    question: &str,
    options: &[String],
    max_selections: u32,
    secret: &[u8],
    extras: super::PollExtras,
) -> wa::Message {
    let super::PollExtras {
        allow_add,
        ends_at_ms,
        anonymous,
        correct,
    } = extras;
    // A quiz's right answer, as whatsapp-rust's quizzes name it (with its hash).
    let correct_answer = correct.map(|name| {
        whatsapp_rust::waproto::proto!(wa::message::poll_creation_message::Option {
            option_hash: Some(hex(&compute_option_hash(&name))),
            option_name: Some(name),
            ..Default::default()
        })
    });
    let poll = whatsapp_rust::waproto::proto!(wa::message::PollCreationMessage {
        name: Some(question.to_owned()),
        options: options
            .iter()
            .map(|name| whatsapp_rust::waproto::proto!(wa::message::poll_creation_message::Option {
                option_name: Some(name.clone()),
                ..Default::default()
            }))
            .collect::<Vec<_>>(),
        selectable_options_count: Some(max_selections),
        poll_content_type: Some(wa::message::PollContentType::TEXT),
        allow_add_option: allow_add.then_some(true),
        end_time: ends_at_ms.and_then(|at| i64::try_from(at).ok()),
        hide_participant_name: anonymous.then_some(true),
        poll_type: correct_answer.is_some().then_some(wa::message::PollType::QUIZ),
        correct_answer: correct_answer.map_or_else(MessageField::none, MessageField::some),
        ..Default::default()
    });
    let mut message = whatsapp_rust::waproto::proto!(wa::Message {
        message_context_info: MessageField::some(whatsapp_rust::waproto::proto!(wa::MessageContextInfo {
            message_secret: Some(secret.to_vec()),
            ..Default::default()
        })),
        ..Default::default()
    });
    if max_selections == 1 {
        message.poll_creation_message_v3 = MessageField::some(poll);
    } else {
        message.poll_creation_message = MessageField::some(poll);
    }
    message
}

/// The message adding `answer` to poll `poll_id` in chat `to`, created by `creator` with
/// `secret`, from `adder` (the user, in the creator's namespace: LID or phone number).
/// `from_me`: the user created the poll.
pub(crate) fn added_answer(
    to: &Jid,
    poll_id: &str,
    creator: &Jid,
    adder: &Jid,
    from_me: bool,
    secret: &[u8],
    answer: &str,
) -> Result<wa::Message, CoreError> {
    use wa::message::secret_encrypted_message::SecretEncType;
    // As a phone sends it (seen decrypted, 2026-12-10): the poll's key names its creator only
    // when it isn't the sender's own poll; the answer has no hash; the message carries a secret
    // of its own.
    let key = whatsapp_rust::waproto::proto!(wa::MessageKey {
        remote_jid: Some(to.to_string()),
        from_me: Some(from_me),
        id: Some(poll_id.to_owned()),
        participant: (to.is_group() && !from_me).then(|| creator.to_string()),
        ..Default::default()
    });
    let inner = whatsapp_rust::waproto::proto!(wa::Message {
        message_context_info: MessageField::some(whatsapp_rust::waproto::proto!(wa::MessageContextInfo {
            message_secret: Some(new_secret()?.to_vec()),
            ..Default::default()
        })),
        poll_add_option_message: MessageField::some(whatsapp_rust::waproto::proto!(wa::message::PollAddOptionMessage {
            poll_creation_message_key: MessageField::some(key.clone()),
            add_option: MessageField::some(whatsapp_rust::waproto::proto!(wa::message::poll_creation_message::Option {
                option_name: Some(answer.to_owned()),
                ..Default::default()
            })),
            ..Default::default()
        })),
        ..Default::default()
    });
    let creator = creator.to_non_ad().to_string();
    let adder = adder.to_non_ad().to_string();
    let context = AddonContext {
        stanza_id: poll_id,
        parent_msg_original_sender: &creator,
        modification_sender: &adder,
        modification_type: ModificationType::PollAddOption,
    };
    let (payload, iv) = encrypt_addon(&inner.encode_to_vec(), secret, &context)
        .map_err(|e| CoreError::Task {
            reason: format!("cannot encrypt the answer: {e}"),
        })?;
    Ok(whatsapp_rust::waproto::proto!(wa::Message {
        secret_encrypted_message: MessageField::some(whatsapp_rust::waproto::proto!(wa::message::SecretEncryptedMessage {
            target_message_key: MessageField::some(key),
            enc_payload: Some(payload),
            enc_iv: Some(iv.to_vec()),
            secret_enc_type: Some(SecretEncType::PollAddOption),
            ..Default::default()
        })),
        ..Default::default()
    }))
}

/// The `<meta>` a phone puts on the stanza of an added answer (seen 2026-12-10). whatsapp-rust
/// labels votes and new polls itself, but not this.
pub(crate) fn added_answer_meta() -> whatsapp_rust::wacore_binary::Node {
    whatsapp_rust::NodeBuilder::new("meta")
        .attr("message_association_type", "poll_add_option")
        .attr("polltype", "add_option")
        .build()
}

fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    bytes.iter().fold(String::with_capacity(bytes.len() * 2), |mut out, b| {
        let _ = write!(out, "{b:02x}");
        out
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use whatsapp_rust::wacore::secret_enc_addon::decrypt_addon;

    #[test]
    fn an_added_answer_opens_with_the_polls_secret() {
        let secret = [7u8; SECRET_SIZE];
        let group: Jid = "120363000000000000@g.us".parse().unwrap();
        let creator: Jid = "15550001@s.whatsapp.net".parse().unwrap();
        let adder: Jid = "15550002@s.whatsapp.net".parse().unwrap();
        let message = added_answer(&group, "POLLID", &creator, &adder, false, &secret, "Soup").unwrap();
        let envelope = message.secret_encrypted_message.as_option().unwrap();
        let context = AddonContext {
            stanza_id: "POLLID",
            parent_msg_original_sender: "15550001@s.whatsapp.net",
            modification_sender: "15550002@s.whatsapp.net",
            modification_type: ModificationType::PollAddOption,
        };
        let plain = decrypt_addon(
            envelope.enc_payload.as_deref().unwrap(),
            envelope.enc_iv.as_deref().unwrap(),
            &secret,
            &context,
        )
        .unwrap();
        let inner = wa::Message::decode_from_slice(&plain).unwrap();
        let added = inner.poll_add_option_message.as_option().unwrap();
        let option = added.add_option.as_option().unwrap();
        assert_eq!(option.option_name.as_deref(), Some("Soup"));
        assert_eq!(option.option_hash, None);
        assert!(inner.message_context_info.as_option().is_some_and(|c| c.message_secret.is_some()));
        assert_eq!(
            added.poll_creation_message_key.as_option().and_then(|k| k.id.as_deref()),
            Some("POLLID")
        );
    }

    #[test]
    fn a_poll_carries_its_options_and_secret() {
        let one = poll_with_options("Lunch?", &["Soup".into(), "Salad".into()], 1, &[1; SECRET_SIZE], super::super::PollExtras { allow_add: true, ends_at_ms: Some(1_800_000_000_000), anonymous: true, correct: Some("Soup".into()) });
        let poll = one.poll_creation_message_v3.as_option().unwrap();
        assert_eq!(poll.allow_add_option, Some(true));
        assert_eq!(poll.end_time, Some(1_800_000_000_000));
        assert_eq!(poll.hide_participant_name, Some(true));
        assert_eq!(poll.poll_type, Some(wa::message::PollType::QUIZ));
        assert_eq!(poll.correct_answer.as_option().and_then(|o| o.option_name.as_deref()), Some("Soup"));
        assert_eq!(poll.options.len(), 2);
        assert!(one.message_context_info.as_option().unwrap().message_secret.is_some());
        let many = poll_with_options("Lunch?", &["Soup".into(), "Salad".into()], 2, &[1; SECRET_SIZE], super::super::PollExtras::default());
        let poll = many.poll_creation_message.as_option().unwrap();
        assert_eq!((poll.allow_add_option, poll.end_time), (None, None));
    }
}
