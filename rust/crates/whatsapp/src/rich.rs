//! Business and interactive messages, events and channel invites (also scheduled calls, a poll's
//! final results, songs and Meta AI's answers), as formatted text: the header in bold, the body,
//! the footer in italics, then the buttons or list entries as bullets. It is stored and shown
//! like a text message (WhatsApp markup, which `markup::to_html` turns into the app's HTML), so
//! it is searchable and the app needs nothing new. Answers to buttons and lists are the chosen
//! option's text.
//!
//! Also: where a message's context (reply, mentions, timer) is.

use chrono::{DateTime, Local, TimeZone};
use whatsapp_rust::prelude::{MessageExt, wa};

/// The context of `base` (an unwrapped message): replies, mentions and timers live there.
pub(crate) fn context_info(base: &wa::Message) -> Option<&wa::ContextInfo> {
    // A message mentioning a group comes wrapped.
    if let Some(inner) = base
        .group_mentioned_message
        .as_option()
        .and_then(|wrapper| wrapper.message.as_option())
    {
        return context_info(inner.get_base_message());
    }
    macro_rules! first {
        ($($field:ident),+ $(,)?) => {
            $(
                if let Some(context) = base
                    .$field
                    .as_option()
                    .and_then(|m| m.context_info.as_option())
                {
                    return Some(context);
                }
            )+
        };
    }
    first!(
        extended_text_message,
        image_message,
        video_message,
        ptv_message,
        audio_message,
        document_message,
        sticker_message,
        location_message,
        live_location_message,
        contact_message,
        contacts_array_message,
        buttons_message,
        buttons_response_message,
        list_message,
        list_response_message,
        template_message,
        template_button_reply_message,
        interactive_message,
        interactive_response_message,
        poll_creation_message,
        poll_creation_message_v2,
        poll_creation_message_v3,
        poll_creation_message_v5,
        poll_creation_message_v6,
        poll_result_snapshot_message,
        poll_result_snapshot_message_v3,
        product_message,
        order_message,
        group_invite_message,
        event_message,
        event_invite_message,
        newsletter_admin_invite_message,
        newsletter_follower_invite_message_v2,
        sticker_pack_message,
        music_message,
        payment_details_message,
    );
    None
}

/// `base` (an unwrapped message) as formatted text, if it is one of the kinds above.
pub(crate) fn text(base: &wa::Message) -> Option<String> {
    text_in(base, &Local)
}

/// [`text`], with times shown in `zone`.
fn text_in<Tz: TimeZone>(base: &wa::Message, zone: &Tz) -> Option<String>
where
    Tz::Offset: std::fmt::Display,
{
    if let Some(m) = base.buttons_message.as_option() {
        return buttons(m);
    }
    if let Some(m) = base.buttons_response_message.as_option() {
        use wa::message::buttons_response_message::Response;
        return match &m.response {
            Some(Response::SelectedDisplayText(text)) => clean(Some(text)),
            _ => None,
        };
    }
    if let Some(m) = base.list_message.as_option() {
        return list(m);
    }
    if let Some(m) = base.list_response_message.as_option() {
        return lines([clean(m.title.as_ref()), clean(m.description.as_ref())]);
    }
    if let Some(m) = base.template_message.as_option() {
        return template(m);
    }
    if let Some(m) = base.template_button_reply_message.as_option() {
        return clean(m.selected_display_text.as_ref());
    }
    if let Some(m) = base.interactive_message.as_option() {
        return interactive(m);
    }
    if let Some(m) = base.interactive_response_message.as_option() {
        return m.body.as_option().and_then(|b| clean(b.text.as_ref()));
    }
    if let Some(m) = base.product_message.as_option() {
        return product(m);
    }
    if let Some(m) = base.order_message.as_option() {
        return order(m);
    }
    if let Some(m) = base.event_message.as_option() {
        return event(m, zone);
    }
    if let Some(m) = base.newsletter_admin_invite_message.as_option() {
        return channel(m.newsletter_name.as_ref(), m.caption.as_ref());
    }
    if let Some(m) = base.newsletter_follower_invite_message_v2.as_option() {
        return channel(m.newsletter_name.as_ref(), m.caption.as_ref());
    }
    // An older form of business template, with a ready-made copy.
    if let Some(m) = base.highly_structured_message.as_option() {
        return m.hydrated_hsm.as_option().and_then(template);
    }
    if let Some(m) = base.scheduled_call_creation_message.as_option() {
        return scheduled_call(m, zone);
    }
    // WhatsApp marks the call itself cancelled; this says so where it happened.
    if let Some(m) = base.scheduled_call_edit_message.as_option() {
        use wa::message::scheduled_call_edit_message::EditType;
        return matches!(m.edit_type, Some(EditType::CANCEL))
            .then(|| "_Scheduled call cancelled_".to_owned());
    }
    if let Some(m) = base.event_invite_message.as_option() {
        return event_invite(m, zone);
    }
    // The final results WhatsApp posts when a poll closes.
    if let Some(m) = base
        .poll_result_snapshot_message
        .as_option()
        .or(base.poll_result_snapshot_message_v3.as_option())
    {
        return poll_results(m);
    }
    if let Some(m) = base.music_message.as_option() {
        return music(m);
    }
    // Meta AI's answers: their text parts.
    if let Some(m) = base.rich_response_message.as_option() {
        let parts: Vec<String> = m
            .submessages
            .iter()
            .filter_map(|part| clean(part.message_text.as_ref()))
            .collect();
        return (!parts.is_empty()).then(|| parts.join("\n\n"));
    }
    // An answer to a question asked in the chat.
    if let Some(m) = base.question_response_message.as_option() {
        return clean(m.text.as_ref());
    }
    None
}

/// What such a message is made of.
#[derive(Default)]
struct Card {
    header: Option<String>,
    body: Vec<Option<String>>,
    footer: Option<String>,
    items: Vec<String>,
}

impl Card {
    fn render(self) -> Option<String> {
        let mut out: Vec<String> = Vec::new();
        if let Some(header) = one_line(self.header) {
            out.push(format!("*{header}*"));
        }
        out.extend(
            self.body
                .into_iter()
                .flatten()
                .filter_map(|b| clean(Some(&b))),
        );
        if let Some(footer) = one_line(self.footer) {
            out.push(format!("_{footer}_"));
        }
        let items: Vec<String> = self
            .items
            .into_iter()
            .filter_map(|item| one_line(Some(item)))
            .collect();
        if !items.is_empty() {
            if !out.is_empty() {
                out.push(String::new());
            }
            out.extend(items.into_iter().map(|item| format!("• {item}")));
        }
        (!out.is_empty()).then(|| out.join("\n"))
    }
}

/// Trimmed, `None` if empty.
fn clean(text: Option<&String>) -> Option<String> {
    text.map(|t| t.trim())
        .filter(|t| !t.is_empty())
        .map(ToOwned::to_owned)
}

/// [`clean`], on one line (markup doesn't span lines).
fn one_line(text: Option<String>) -> Option<String> {
    clean(text.as_ref()).map(|t| t.split_whitespace().collect::<Vec<_>>().join(" "))
}

/// The non-empty ones, one per line.
fn lines<const N: usize>(parts: [Option<String>; N]) -> Option<String> {
    let parts: Vec<String> = parts.into_iter().flatten().collect();
    (!parts.is_empty()).then(|| parts.join("\n"))
}

/// "Label — detail" (a link, a number), or just the label.
fn labelled(label: Option<&String>, detail: Option<&String>) -> Option<String> {
    let label = clean(label);
    let detail = clean(detail);
    match (label, detail) {
        (Some(label), Some(detail)) if label != detail => Some(format!("{label} — {detail}")),
        (label, detail) => label.or(detail),
    }
}

fn buttons(m: &wa::message::ButtonsMessage) -> Option<String> {
    use wa::message::buttons_message::Header;
    Card {
        header: match &m.header {
            Some(Header::Text(text)) => Some(text.clone()),
            _ => None,
        },
        body: vec![m.content_text.clone()],
        footer: m.footer_text.clone(),
        items: m
            .buttons
            .iter()
            .filter_map(|b| {
                b.button_text
                    .as_option()
                    .and_then(|t| t.display_text.clone())
            })
            .collect(),
    }
    .render()
}

fn list(m: &wa::message::ListMessage) -> Option<String> {
    Card {
        header: m.title.clone(),
        body: vec![m.description.clone()],
        footer: m.footer_text.clone(),
        items: m
            .sections
            .iter()
            .flat_map(|section| &section.rows)
            .filter_map(|row| labelled(row.title.as_ref(), row.description.as_ref()))
            .collect(),
    }
    .render()
}

fn template(m: &wa::message::TemplateMessage) -> Option<String> {
    use wa::message::template_message::Format;
    let shown = match &m.format {
        Some(Format::HydratedFourRowTemplate(t)) => hydrated(t),
        Some(Format::InteractiveMessageTemplate(i)) => interactive(i),
        // Its text needs WhatsApp's localisation data; the hydrated copy below has it.
        _ => None,
    };
    shown.or_else(|| m.hydrated_template.as_option().and_then(hydrated))
}

fn hydrated(t: &wa::message::template_message::HydratedFourRowTemplate) -> Option<String> {
    use wa::{
        hydrated_template_button::HydratedButton,
        message::template_message::hydrated_four_row_template::Title,
    };
    Card {
        header: match &t.title {
            Some(Title::HydratedTitleText(text)) => Some(text.clone()),
            _ => None,
        },
        body: vec![t.hydrated_content_text.clone()],
        footer: t.hydrated_footer_text.clone(),
        items: t
            .hydrated_buttons
            .iter()
            .filter_map(|b| match b.hydrated_button.as_ref()? {
                HydratedButton::QuickReplyButton(b) => clean(b.display_text.as_ref()),
                HydratedButton::UrlButton(b) => labelled(b.display_text.as_ref(), b.url.as_ref()),
                HydratedButton::CallButton(b) => {
                    labelled(b.display_text.as_ref(), b.phone_number.as_ref())
                }
                _ => None,
            })
            .collect(),
    }
    .render()
}

fn interactive(m: &wa::message::InteractiveMessage) -> Option<String> {
    use wa::message::interactive_message::InteractiveMessage as Kind;
    let header = m.header.as_option();
    let items = match &m.interactive_message {
        Some(Kind::NativeFlowMessage(flow)) => flow
            .buttons
            .iter()
            .filter_map(|b| native_flow_button(b.button_params_json.as_deref()?))
            .collect(),
        Some(Kind::CarouselMessage(carousel)) => carousel
            .cards
            .iter()
            .filter_map(|card| {
                let title = card.header.as_option().and_then(|h| h.title.as_ref());
                let body = card.body.as_option().and_then(|b| b.text.as_ref());
                labelled(title, body)
            })
            .collect(),
        _ => Vec::new(),
    };
    Card {
        header: header.and_then(|h| h.title.clone()),
        body: vec![
            header.and_then(|h| h.subtitle.clone()),
            m.body.as_option().and_then(|b| b.text.clone()),
        ],
        footer: m.footer.as_option().and_then(|f| f.text.clone()),
        items,
    }
    .render()
}

/// A native flow button's label (and link, number or code to copy), from its parameters.
fn native_flow_button(params: &str) -> Option<String> {
    let params: serde_json::Value = serde_json::from_str(params).ok()?;
    let field = |name: &str| {
        params
            .get(name)
            .and_then(|v| v.as_str())
            .map(ToOwned::to_owned)
    };
    let label = field("display_text").or_else(|| field("title"));
    let detail = field("url")
        .or_else(|| field("phone_number"))
        .or_else(|| field("copy_code"));
    labelled(label.as_ref(), detail.as_ref())
}

/// "INR 499.00" from WhatsApp's thousandths.
fn price(amount_1000: Option<i64>, currency: Option<&String>) -> Option<String> {
    let amount = amount_1000?;
    let sign = if amount < 0 { "-" } else { "" };
    let amount = amount.unsigned_abs();
    let value = format!("{sign}{}.{:02}", amount / 1000, amount % 1000 / 10);
    Some(match clean(currency) {
        Some(currency) => format!("{currency} {value}"),
        None => value,
    })
}

fn product(m: &wa::message::ProductMessage) -> Option<String> {
    let product = m.product.as_option();
    let catalog = m.catalog.as_option();
    Card {
        header: product
            .and_then(|p| clean(p.title.as_ref()))
            .or_else(|| catalog.and_then(|c| c.title.clone())),
        body: vec![
            product
                .and_then(|p| clean(p.description.as_ref()))
                .or_else(|| catalog.and_then(|c| c.description.clone())),
            product.and_then(|p| {
                price(
                    p.sale_price_amount1000.or(p.price_amount1000),
                    p.currency_code.as_ref(),
                )
            }),
            m.body.clone(),
        ],
        footer: m.footer.clone(),
        items: product.and_then(|p| p.url.clone()).into_iter().collect(),
    }
    .render()
}

fn order(m: &wa::message::OrderMessage) -> Option<String> {
    let count = m.item_count.filter(|n| *n > 0).map(|n| {
        if n == 1 {
            "1 item".to_owned()
        } else {
            format!("{n} items")
        }
    });
    let total = price(m.total_amount1000, m.total_currency_code.as_ref());
    let summary = match (count, total) {
        (Some(count), Some(total)) => Some(format!("{count} · {total}")),
        (count, total) => count.or(total),
    };
    Card {
        header: m.order_title.clone(),
        body: vec![m.message.clone(), summary],
        ..Default::default()
    }
    .render()
}

fn event<Tz: TimeZone>(m: &wa::message::EventMessage, zone: &Tz) -> Option<String>
where
    Tz::Offset: std::fmt::Display,
{
    let name = one_line(m.name.clone())?;
    // Struck through when it was cancelled.
    let header = if m.is_canceled.unwrap_or(false) {
        format!("~{name}~")
    } else {
        format!("*{name}*")
    };
    let place = m.location.as_option().and_then(|l| {
        labelled(l.name.as_ref(), l.address.as_ref()).or_else(|| {
            let (lat, lon) = (l.degrees_latitude?, l.degrees_longitude?);
            Some(format!("{lat:.5}, {lon:.5}"))
        })
    });
    lines([
        Some(header),
        when(m.start_time, m.end_time, zone),
        place.map(|p| format!("📍 {p}")),
        clean(m.description.as_ref()),
        clean(m.join_link.as_ref()),
    ])
}

/// "📅 Mon 30 Nov 2026, 18:30 – 20:30" (the end's date only if it differs), from Unix seconds.
fn when<Tz: TimeZone>(start: Option<i64>, end: Option<i64>, zone: &Tz) -> Option<String>
where
    Tz::Offset: std::fmt::Display,
{
    let time = |secs: Option<i64>| {
        DateTime::from_timestamp(secs.filter(|s| *s > 0)?, 0).map(|t| t.with_timezone(zone))
    };
    let start = time(start)?;
    let mut when = start.format("%a %-d %b %Y, %H:%M").to_string();
    if let Some(end) = time(end).filter(|end| *end > start) {
        let same_day = end.date_naive() == start.date_naive();
        when.push_str(" – ");
        when.push_str(
            &end.format(if same_day {
                "%H:%M"
            } else {
                "%a %-d %b %Y, %H:%M"
            })
            .to_string(),
        );
    }
    Some(format!("📅 {when}"))
}

/// An invitation to an event (the event itself lives elsewhere, e.g. in a community).
fn event_invite<Tz: TimeZone>(m: &wa::message::EventInviteMessage, zone: &Tz) -> Option<String>
where
    Tz::Offset: std::fmt::Display,
{
    let name = one_line(m.event_title.clone())?;
    let header = if m.is_canceled.unwrap_or(false) {
        format!("~{name}~")
    } else {
        format!("*{name}*")
    };
    lines([
        Some(header),
        when(m.start_time, m.end_time, zone),
        clean(m.location_name.as_ref()).map(|p| format!("📍 {p}")),
        clean(m.caption.as_ref()),
        clean(m.call_link.as_ref()),
    ])
}

/// A call planned for later: its title, when, and whether it is a video call.
fn scheduled_call<Tz: TimeZone>(
    m: &wa::message::ScheduledCallCreationMessage,
    zone: &Tz,
) -> Option<String>
where
    Tz::Offset: std::fmt::Display,
{
    use wa::message::scheduled_call_creation_message::CallType;
    let title = one_line(m.title.clone()).unwrap_or_else(|| "Scheduled call".to_owned());
    let kind = if matches!(m.call_type, Some(CallType::VIDEO)) {
        "_Scheduled video call_"
    } else {
        "_Scheduled voice call_"
    };
    lines([
        Some(format!("📞 *{title}*")),
        when(m.scheduled_timestamp_ms.map(|ms| ms / 1000), None, zone),
        Some(kind.to_owned()),
    ])
}

/// A poll's final results: the question, then each answer's votes.
fn poll_results(m: &wa::message::PollResultSnapshotMessage) -> Option<String> {
    let mut out = vec![format!(
        "📊 *{}*",
        one_line(m.name.clone()).unwrap_or_else(|| "Poll results".to_owned())
    )];
    for vote in &m.poll_votes {
        let Some(answer) = one_line(vote.option_name.clone()) else {
            continue;
        };
        let count = vote.option_vote_count.unwrap_or(0).max(0);
        let unit = if count == 1 { "vote" } else { "votes" };
        out.push(format!("{answer}: {count} {unit}"));
    }
    Some(out.join("\n"))
}

/// A song: its title and artist, and its link.
fn music(m: &wa::message::MusicMessage) -> Option<String> {
    let song = m.embedded_music.as_option();
    let title = song.and_then(|s| one_line(s.title.clone()));
    let artist = song.and_then(|s| one_line(s.author.clone()));
    let header = match (title, artist) {
        (Some(title), Some(artist)) => Some(format!("🎵 *{title}* — {artist}")),
        (Some(title), None) => Some(format!("🎵 *{title}*")),
        (None, Some(artist)) => Some(format!("🎵 {artist}")),
        (None, None) => None,
    };
    let link = clean(m.song_uri.as_ref());
    if header.is_none() && link.is_none() {
        return None;
    }
    lines([header, link])
}

fn channel(name: Option<&String>, caption: Option<&String>) -> Option<String> {
    Card {
        header: clean(name).map(|n| format!("📢 {n}")),
        body: vec![caption.cloned()],
        ..Default::default()
    }
    .render()
}

#[cfg(test)]
mod tests {
    use chrono::FixedOffset;
    use whatsapp_rust::prelude::MessageField;

    use super::*;
    use crate::{convert, messages::StoredBody};

    fn shown(message: &wa::Message) -> Option<String> {
        text_in(message, &FixedOffset::east_opt(5 * 3600 + 1800).unwrap())
    }

    #[test]
    fn buttons_and_answers() {
        use wa::message::{
            buttons_message::{Button, Header, button::ButtonText},
            buttons_response_message::Response,
        };
        let button = |text: &str| {
            whatsapp_rust::waproto::proto!(Button {
                button_text: MessageField::some(whatsapp_rust::waproto::proto!(ButtonText {
                    display_text: Some(text.into()),
                })),
                ..Default::default()
            })
        };
        let message = whatsapp_rust::waproto::proto!(wa::Message {
            buttons_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ButtonsMessage {
                    header: Some(Header::Text("Your order".into())),
                    content_text: Some("Is it still wanted?".into()),
                    footer_text: Some("Shop".into()),
                    buttons: vec![button("Yes"), button(" No ")],
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&message).as_deref(),
            Some("*Your order*\nIs it still wanted?\n_Shop_\n\n• Yes\n• No")
        );
        // Stored as text, shown with the header in bold.
        let Some(StoredBody::Text { text, .. }) = convert::body(&message) else {
            panic!("not text");
        };
        let html = crate::markup::to_html(&text).unwrap();
        assert!(html.starts_with("<b>Your order</b><br>"), "{html}");

        let answer = whatsapp_rust::waproto::proto!(wa::Message {
            buttons_response_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ButtonsResponseMessage {
                    selected_button_id: Some("1".into()),
                    response: Some(Response::SelectedDisplayText("Yes".into())),
                    context_info: MessageField::some(whatsapp_rust::waproto::proto!(
                        wa::ContextInfo {
                            stanza_id: Some("Q".into()),
                            ..Default::default()
                        }
                    )),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(shown(&answer).as_deref(), Some("Yes"));
        // It quotes the message it answers.
        assert_eq!(convert::quote(&answer).map(|q| q.id).as_deref(), Some("Q"));
    }

    #[test]
    fn lists_templates_and_interactive() {
        use wa::message::list_message::{Row, Section};
        let row = |title: &str, description: Option<&str>| {
            whatsapp_rust::waproto::proto!(Row {
                title: Some(title.into()),
                description: description.map(Into::into),
                ..Default::default()
            })
        };
        let list = whatsapp_rust::waproto::proto!(wa::Message {
            list_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ListMessage {
                    title: Some("Menu".into()),
                    description: Some("Pick one".into()),
                    sections: vec![whatsapp_rust::waproto::proto!(Section {
                        title: Some("Food".into()),
                        rows: vec![row("Pizza", Some("Cheese")), row("Salad", None)],
                    })],
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&list).as_deref(),
            Some("*Menu*\nPick one\n\n• Pizza — Cheese\n• Salad")
        );
        let answer = whatsapp_rust::waproto::proto!(wa::Message {
            list_response_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ListResponseMessage {
                    title: Some("Pizza".into()),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(shown(&answer).as_deref(), Some("Pizza"));

        use wa::{
            HydratedTemplateButton,
            hydrated_template_button::{HydratedButton, HydratedURLButton},
            message::template_message::{
                Format, HydratedFourRowTemplate, hydrated_four_row_template::Title,
            },
        };
        let template = whatsapp_rust::waproto::proto!(wa::Message {
            template_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::TemplateMessage {
                    format: Some(Format::HydratedFourRowTemplate(Box::new(
                        whatsapp_rust::waproto::proto!(HydratedFourRowTemplate {
                            title: Some(Title::HydratedTitleText("Ticket".into())),
                            hydrated_content_text: Some("Seat 4A".into()),
                            hydrated_buttons: vec![whatsapp_rust::waproto::proto!(
                                HydratedTemplateButton {
                                    hydrated_button: Some(HydratedButton::UrlButton(Box::new(
                                        whatsapp_rust::waproto::proto!(HydratedURLButton {
                                            display_text: Some("Open".into()),
                                            url: Some("https://example.com/t".into()),
                                            ..Default::default()
                                        }),
                                    ))),
                                    ..Default::default()
                                }
                            )],
                            ..Default::default()
                        }),
                    ))),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&template).as_deref(),
            Some("*Ticket*\nSeat 4A\n\n• Open — https://example.com/t")
        );

        use wa::message::interactive_message::{
            Body, InteractiveMessage as Kind, NativeFlowMessage,
            native_flow_message::NativeFlowButton,
        };
        let interactive = whatsapp_rust::waproto::proto!(wa::Message {
            interactive_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::InteractiveMessage {
                    body: MessageField::some(whatsapp_rust::waproto::proto!(Body {
                        text: Some("Choose".into()),
                    })),
                    interactive_message: Some(Kind::NativeFlowMessage(Box::new(
                        whatsapp_rust::waproto::proto!(NativeFlowMessage {
                            buttons: vec![
                                whatsapp_rust::waproto::proto!(NativeFlowButton {
                                    name: Some("quick_reply".into()),
                                    button_params_json: Some(
                                        r#"{"display_text":"Later","id":"x"}"#.into()
                                    ),
                                }),
                                whatsapp_rust::waproto::proto!(NativeFlowButton {
                                    name: Some("broken".into()),
                                    button_params_json: Some("{".into()),
                                }),
                            ],
                            ..Default::default()
                        })
                    ))),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(shown(&interactive).as_deref(), Some("Choose\n\n• Later"));
    }

    #[test]
    fn events_products_and_orders() {
        let event = whatsapp_rust::waproto::proto!(wa::Message {
            event_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::EventMessage {
                    name: Some("Dinner".into()),
                    // 2026-11-30 13:00 UTC = 18:30 at +05:30, until 20:30.
                    start_time: Some(1_796_043_600),
                    end_time: Some(1_796_050_800),
                    location: MessageField::some(whatsapp_rust::waproto::proto!(
                        wa::message::LocationMessage {
                            name: Some("Cafe".into()),
                            address: Some("Main St 1".into()),
                            ..Default::default()
                        }
                    )),
                    description: Some("Bring friends".into()),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&event).as_deref(),
            Some("*Dinner*\n📅 Mon 30 Nov 2026, 18:30 – 20:30\n📍 Cafe — Main St 1\nBring friends")
        );
        let mut cancelled = event.clone();
        cancelled.event_message.as_option_mut().unwrap().is_canceled = Some(true);
        assert!(shown(&cancelled).unwrap().starts_with("~Dinner~\n"));

        use wa::message::product_message::ProductSnapshot;
        let product = whatsapp_rust::waproto::proto!(wa::Message {
            product_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ProductMessage {
                    product: MessageField::some(whatsapp_rust::waproto::proto!(ProductSnapshot {
                        title: Some("Mug".into()),
                        currency_code: Some("INR".into()),
                        price_amount1000: Some(499_500),
                        ..Default::default()
                    })),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(shown(&product).as_deref(), Some("*Mug*\nINR 499.50"));

        let order = whatsapp_rust::waproto::proto!(wa::Message {
            order_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::OrderMessage {
                    order_title: Some("Order".into()),
                    item_count: Some(3),
                    total_amount1000: Some(1_200_000),
                    total_currency_code: Some("EUR".into()),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&order).as_deref(),
            Some("*Order*\n3 items · EUR 1200.00")
        );

        // Nothing else is one of these.
        assert_eq!(shown(&wa::Message::default()), None);
    }

    #[test]
    fn scheduled_calls_invites_and_songs() {
        use wa::message::{
            scheduled_call_creation_message::CallType, scheduled_call_edit_message::EditType,
        };
        let call = whatsapp_rust::waproto::proto!(wa::Message {
            scheduled_call_creation_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ScheduledCallCreationMessage {
                    // 2026-11-30 13:00 UTC = 18:30 at +05:30.
                    scheduled_timestamp_ms: Some(1_796_043_600_000),
                    call_type: Some(CallType::VIDEO),
                    title: Some("Standup".into()),
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&call).as_deref(),
            Some("📞 *Standup*\n📅 Mon 30 Nov 2026, 18:30\n_Scheduled video call_")
        );
        let cancel = whatsapp_rust::waproto::proto!(wa::Message {
            scheduled_call_edit_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::ScheduledCallEditMessage {
                    edit_type: Some(EditType::CANCEL),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&cancel).as_deref(),
            Some("_Scheduled call cancelled_")
        );

        let invite = whatsapp_rust::waproto::proto!(wa::Message {
            event_invite_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::EventInviteMessage {
                    event_title: Some("Dinner".into()),
                    start_time: Some(1_796_043_600),
                    location_name: Some("Cafe".into()),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(
            shown(&invite).as_deref(),
            Some("*Dinner*\n📅 Mon 30 Nov 2026, 18:30\n📍 Cafe")
        );

        let song = whatsapp_rust::waproto::proto!(wa::Message {
            music_message: MessageField::some(whatsapp_rust::waproto::proto!(
                wa::message::MusicMessage {
                    embedded_music: MessageField::some(whatsapp_rust::waproto::proto!(
                        wa::EmbeddedMusic {
                            title: Some("Song".into()),
                            author: Some("Band".into()),
                            ..Default::default()
                        }
                    )),
                    ..Default::default()
                }
            )),
            ..Default::default()
        });
        assert_eq!(shown(&song).as_deref(), Some("🎵 *Song* — Band"));
    }
}
