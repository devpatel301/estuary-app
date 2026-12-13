//! WhatsApp payments (UPI in India): requests, payments sent, bill splits, reminders, payment
//! records, and declines and cancellations. Estuary can't pay (it isn't a payments app), so they
//! show as text in WhatsApp's markup, like the business messages in `rich`: "*Payment request* ·
//! ₹500.00" and the note.

use whatsapp_rust::prelude::wa;

/// The text a payment message shows, or `None` if `message` isn't one.
pub(crate) fn text(message: &wa::Message) -> Option<String> {
    if let Some(m) = message.request_payment_message.as_option() {
        let amount = m.amount.as_option().and_then(money).or_else(|| {
            m.amount1000.map(|amount| {
                format_amount(amount as f64 / 1000.0, m.currency_code_iso4217.as_deref())
            })
        });
        return Some(card(
            "Payment request",
            amount,
            note(m.note_message.as_option()),
        ));
    }
    if let Some(m) = message.send_payment_message.as_option() {
        return Some(card("Payment sent", None, note(m.note_message.as_option())));
    }
    if let Some(m) = message.split_payment_message.as_option() {
        use wa::message::split_payment_participant::SplitPaymentStatus;
        let amount = m.total_amount.as_option().and_then(money);
        let people = m.participants.len();
        let paid = m
            .participants
            .iter()
            .filter(|p| p.status == Some(SplitPaymentStatus::PAID))
            .count();
        let progress = (people > 0).then(|| format!("{paid} of {people} paid"));
        let description = m
            .description
            .as_deref()
            .map(str::trim)
            .filter(|d| !d.is_empty())
            .map(ToOwned::to_owned);
        let detail = match (description, progress) {
            (Some(d), Some(p)) => Some(format!("{d}\n{p}")),
            (d, p) => d.or(p),
        };
        return Some(card("Split bill", amount, detail));
    }
    if message.decline_payment_request_message.is_set() {
        return Some("_Payment request declined_".to_owned());
    }
    if message.cancel_payment_request_message.is_set() {
        return Some("_Payment request cancelled_".to_owned());
    }
    if message.payment_invite_message.is_set() {
        return Some("_Invited you to send and receive payments on WhatsApp_".to_owned());
    }
    if let Some(m) = message.payment_reminder_message.as_option() {
        let description = m
            .description
            .as_deref()
            .map(str::trim)
            .filter(|d| !d.is_empty())
            .map(ToOwned::to_owned);
        return Some(card(
            "Payment reminder",
            m.amount.as_option().and_then(money),
            description,
        ));
    }
    // A record of a payment (UPI): who paid whom.
    if let Some(m) = message.payment_details_message.as_option() {
        let name = |n: &Option<String>| {
            n.as_deref()
                .map(str::trim)
                .filter(|n| !n.is_empty())
                .map(ToOwned::to_owned)
        };
        let parties = match (name(&m.payer_name), name(&m.payee_name)) {
            (Some(payer), Some(payee)) => Some(format!("{payer} → {payee}")),
            (None, Some(payee)) => Some(format!("To {payee}")),
            (Some(payer), None) => Some(format!("From {payer}")),
            (None, None) => None,
        };
        return Some(card(
            "Payment",
            m.amount.as_option().and_then(money),
            parties,
        ));
    }
    None
}

/// "*Title* · amount", then the detail on its own line.
fn card(title: &str, amount: Option<String>, detail: Option<String>) -> String {
    let mut text = format!("💸 *{title}*");
    if let Some(amount) = amount {
        text.push_str(" · ");
        text.push_str(&amount);
    }
    if let Some(detail) = detail {
        text.push('\n');
        text.push_str(&detail);
    }
    text
}

/// The text of a payment's note.
fn note(message: Option<&wa::Message>) -> Option<String> {
    let message = message?;
    message
        .conversation
        .clone()
        .or_else(|| {
            message
                .extended_text_message
                .as_option()
                .and_then(|m| m.text.clone())
        })
        .map(|text| text.trim().to_owned())
        .filter(|text| !text.is_empty())
}

/// An amount: `value` in units of 1/`offset` of the currency.
fn money(m: &wa::Money) -> Option<String> {
    let value = m.value?;
    let offset = m.offset.filter(|o| *o > 0).unwrap_or(1);
    Some(format_amount(
        value as f64 / f64::from(offset),
        m.currency_code.as_deref(),
    ))
}

/// "₹1,200.50" for India's rupee (grouped the Indian way), "USD 12.00" for others without a sign.
fn format_amount(amount: f64, currency: Option<&str>) -> String {
    let code = currency.unwrap_or("").to_ascii_uppercase();
    let symbol = match code.as_str() {
        "INR" => Some("₹"),
        "USD" => Some("$"),
        "EUR" => Some("€"),
        "GBP" => Some("£"),
        "BRL" => Some("R$"),
        _ => None,
    };
    let cents = (amount * 100.0).round() as i64;
    let (whole, fraction) = (cents.abs() / 100, cents.abs() % 100);
    let digits = whole.to_string();
    let grouped = if code == "INR" {
        indian_groups(&digits)
    } else {
        thousands(&digits)
    };
    let sign = if cents < 0 { "-" } else { "" };
    match symbol {
        Some(symbol) => format!("{sign}{symbol}{grouped}.{fraction:02}"),
        None if code.is_empty() => format!("{sign}{grouped}.{fraction:02}"),
        None => format!("{sign}{code} {grouped}.{fraction:02}"),
    }
}

/// "1234567" → "1,234,567".
fn thousands(digits: &str) -> String {
    let mut out = String::new();
    for (i, c) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            out.push(',');
        }
        out.push(c);
    }
    out
}

/// "1234567" → "12,34,567" (the last three digits, then pairs).
fn indian_groups(digits: &str) -> String {
    if digits.len() <= 3 {
        return digits.to_owned();
    }
    let (head, tail) = digits.split_at(digits.len() - 3);
    let mut out = String::new();
    for (i, c) in head.chars().enumerate() {
        if i > 0 && (head.len() - i).is_multiple_of(2) {
            out.push(',');
        }
        out.push(c);
    }
    format!("{out},{tail}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_amounts() {
        assert_eq!(format_amount(1234567.5, Some("INR")), "₹12,34,567.50");
        assert_eq!(format_amount(500.0, Some("inr")), "₹500.00");
        assert_eq!(format_amount(1234.0, Some("USD")), "$1,234.00");
        assert_eq!(format_amount(9.99, Some("CHF")), "CHF 9.99");
    }

    #[test]
    fn shows_requests_and_splits() {
        let request = whatsapp_rust::waproto::proto!(wa::Message {
            request_payment_message: whatsapp_rust::prelude::MessageField::some(
                whatsapp_rust::waproto::proto!(wa::message::RequestPaymentMessage {
                    amount: whatsapp_rust::prelude::MessageField::some(
                        whatsapp_rust::waproto::proto!(wa::Money {
                            value: Some(50000),
                            offset: Some(100),
                            currency_code: Some("INR".into()),
                        })
                    ),
                    note_message: whatsapp_rust::prelude::MessageField::some(
                        whatsapp_rust::waproto::proto!(wa::Message {
                            conversation: Some("Dinner".into()),
                            ..Default::default()
                        })
                    ),
                    ..Default::default()
                }),
            ),
            ..Default::default()
        });
        assert_eq!(
            text(&request).unwrap(),
            "💸 *Payment request* · ₹500.00\nDinner"
        );
        assert_eq!(text(&wa::Message::default()), None);
    }
}
