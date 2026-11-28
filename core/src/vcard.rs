//! Contact cards (vCard 3.0), as WhatsApp sends them: just enough to show a name and numbers,
//! and to write a card for a contact the user shares.

use crate::api::types::ContactCard;

/// Name, numbers and WhatsApp IDs (`waid=` on a `TEL` line) of a vCard; `fallback_name` when it
/// has none.
pub(crate) fn parse(vcard: &str, fallback_name: Option<&str>) -> ContactCard {
    let mut full_name = None;
    let mut structured = None;
    let mut phones = Vec::new();
    let mut whatsapp_ids = Vec::new();
    for line in unfold(vcard) {
        let Some((head, value)) = line.split_once(':') else {
            continue;
        };
        let mut params = head.split(';');
        // "item1.TEL" → "TEL"
        let name = params
            .next()
            .unwrap_or_default()
            .rsplit('.')
            .next()
            .unwrap_or_default()
            .to_ascii_uppercase();
        match name.as_str() {
            "FN" => full_name = Some(unescape(value)),
            "N" => {
                // Family;Given;Middle;Prefix;Suffix
                let parts: Vec<String> = value.split(';').map(unescape).collect();
                let given = [
                    parts.get(3),
                    parts.get(1),
                    parts.get(2),
                    parts.first(),
                    parts.get(4),
                ];
                let joined = given
                    .into_iter()
                    .flatten()
                    .filter(|p| !p.is_empty())
                    .cloned()
                    .collect::<Vec<_>>()
                    .join(" ");
                structured = Some(joined).filter(|n| !n.is_empty());
            }
            "TEL" => {
                let number = unescape(value).trim().to_owned();
                if !number.is_empty() {
                    phones.push(number);
                }
                for param in params {
                    if let Some(id) = param.trim().strip_prefix("waid=") {
                        let digits: String = id.chars().filter(char::is_ascii_digit).collect();
                        if !digits.is_empty() {
                            whatsapp_ids.push(digits);
                        }
                    }
                }
            }
            _ => {}
        }
    }
    let name = full_name
        .filter(|n| !n.trim().is_empty())
        .or(structured)
        .or_else(|| fallback_name.map(str::to_owned))
        .or_else(|| phones.first().cloned())
        .unwrap_or_default();
    ContactCard {
        name,
        phones,
        whatsapp_ids,
        vcard: vcard.to_owned(),
    }
}

/// A vCard for `name` with `phones`; numbers in international format (`+…`) also get WhatsApp's
/// `waid=`, so WhatsApp offers to message them.
pub(crate) fn build(name: &str, phones: &[String]) -> String {
    let mut card = String::from("BEGIN:VCARD\r\nVERSION:3.0\r\n");
    card.push_str(&format!("N:;{};;;\r\n", escape(name)));
    card.push_str(&format!("FN:{}\r\n", escape(name)));
    for phone in phones {
        let digits: String = phone.chars().filter(char::is_ascii_digit).collect();
        if phone.trim_start().starts_with('+') && !digits.is_empty() {
            card.push_str(&format!(
                "TEL;type=CELL;waid={digits}:{}\r\n",
                escape(phone.trim())
            ));
        } else {
            card.push_str(&format!("TEL;type=CELL:{}\r\n", escape(phone.trim())));
        }
    }
    card.push_str("END:VCARD\r\n");
    card
}

/// Joins folded lines (a line starting with a space or tab continues the previous one).
fn unfold(vcard: &str) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    for raw in vcard.lines() {
        let raw = raw.trim_end_matches('\r');
        if let Some(rest) = raw.strip_prefix([' ', '\t'])
            && let Some(last) = lines.last_mut()
        {
            last.push_str(rest);
            continue;
        }
        lines.push(raw.to_owned());
    }
    lines
}

fn unescape(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    let mut chars = value.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            match chars.next() {
                Some('n' | 'N') => out.push('\n'),
                Some(other) => out.push(other),
                None => {}
            }
        } else {
            out.push(c);
        }
    }
    out
}

fn escape(value: &str) -> String {
    value
        .replace('\\', "\\\\")
        .replace(',', "\\,")
        .replace(';', "\\;")
        .replace('\n', "\\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_whatsapp_cards() {
        let card = parse(
            "BEGIN:VCARD\nVERSION:3.0\nN:Doe;Jane;;;\nFN:Jane Doe\nitem1.TEL;waid=919876543210:+91 98765 43210\nitem1.X-ABLabel:Mobile\nEND:VCARD",
            None,
        );
        assert_eq!(card.name, "Jane Doe");
        assert_eq!(card.phones, vec!["+91 98765 43210"]);
        assert_eq!(card.whatsapp_ids, vec!["919876543210"]);
    }

    #[test]
    fn builds_cards_that_read_back() {
        let built = build(
            "Ann; Lee",
            &["+1 555 0100".to_owned(), "555-0199".to_owned()],
        );
        let card = parse(&built, None);
        assert_eq!(card.name, "Ann; Lee");
        assert_eq!(card.phones.len(), 2);
        assert_eq!(card.whatsapp_ids, vec!["15550100"]);
    }

    #[test]
    fn falls_back_to_structured_name_then_number() {
        assert_eq!(
            parse("BEGIN:VCARD\nN:Roe;Rick\nEND:VCARD", None).name,
            "Rick Roe"
        );
        assert_eq!(parse("BEGIN:VCARD\nTEL:123\nEND:VCARD", None).name, "123");
    }
}
