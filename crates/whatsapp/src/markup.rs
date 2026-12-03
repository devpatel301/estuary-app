//! WhatsApp's text formatting (`*bold*`, `_italic_`, `~strike~`, `` `code` ``, ```` ```mono``` ````,
//! `> quote`) as a small, safe HTML subset for the app to render. Everything else is escaped, so
//! the result never contains markup the sender typed.

/// `text` as HTML if it uses any WhatsApp formatting, else `None` (shown as plain text).
pub(crate) fn to_html(text: &str) -> Option<String> {
    let has_markup =
        text.contains(['*', '_', '~', '`']) || text.lines().any(|l| l.starts_with("> "));
    has_markup.then(|| render(text))
}

/// `text` as HTML, formatted or not (lines joined with `<br>`).
pub(crate) fn render(text: &str) -> String {
    let mut html = String::with_capacity(text.len() + 32);
    let mut in_quote = false;
    // Lines of an open ``` block.
    let mut block: Option<Vec<String>> = None;
    let mut first = true;
    for line in text.split('\n') {
        if let Some(lines) = block.as_mut() {
            match line.find("```") {
                Some(end) => {
                    if end > 0 {
                        lines.push(escape(&line[..end]));
                    }
                    flush_block(block.take().unwrap_or_default(), &mut html);
                    inline(&line[end + 3..], &mut html);
                }
                None => lines.push(escape(line)),
            }
            continue;
        }
        let quote = line.strip_prefix("> ");
        if quote.is_some() != in_quote {
            html.push_str(if in_quote {
                "</blockquote>"
            } else {
                "<blockquote>"
            });
            in_quote = quote.is_some();
        } else if !first {
            html.push_str("<br>");
        }
        first = false;
        let line = quote.unwrap_or(line);
        match line.find("```") {
            Some(start) => {
                let rest = &line[start + 3..];
                inline(&line[..start], &mut html);
                if let Some(end) = rest.find("```") {
                    html.push_str("<code>");
                    html.push_str(&escape(&rest[..end]));
                    html.push_str("</code>");
                    inline(&rest[end + 3..], &mut html);
                } else {
                    let mut lines = Vec::new();
                    if !rest.is_empty() {
                        lines.push(escape(rest));
                    }
                    block = Some(lines);
                }
            }
            None => inline(line, &mut html),
        }
    }
    if let Some(lines) = block {
        flush_block(lines, &mut html);
    }
    if in_quote {
        html.push_str("</blockquote>");
    }
    html
}

fn flush_block(lines: Vec<String>, html: &mut String) {
    html.push_str("<pre>");
    html.push_str(&lines.join("<br>"));
    html.push_str("</pre>");
}

/// One line: `*bold*`, `_italic_`, `~strike~` and `` `code` ``, which open after a non-word
/// character and close before one, around text that doesn't start or end with a space.
fn inline(line: &str, html: &mut String) {
    let chars: Vec<char> = line.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        let tag = match c {
            '*' => Some("b"),
            '_' => Some("i"),
            '~' => Some("del"),
            '`' => Some("code"),
            _ => None,
        };
        if let Some(tag) = tag {
            let opens = i == 0 || !chars[i - 1].is_alphanumeric();
            let next_ok = chars
                .get(i + 1)
                .is_some_and(|n| !n.is_whitespace() && *n != c);
            if opens
                && next_ok
                && let Some(end) = (i + 2..chars.len()).find(|&j| {
                    chars[j] == c
                        && !chars[j - 1].is_whitespace()
                        && chars.get(j + 1).is_none_or(|n| !n.is_alphanumeric())
                })
            {
                let inner: String = chars[i + 1..end].iter().collect();
                html.push('<');
                html.push_str(tag);
                html.push('>');
                if tag == "code" {
                    html.push_str(&escape(&inner));
                } else {
                    inline(&inner, html);
                }
                html.push_str("</");
                html.push_str(tag);
                html.push('>');
                i = end + 1;
                continue;
            }
        }
        push_escaped(c, html);
        i += 1;
    }
}

pub(crate) fn escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        push_escaped(c, &mut out);
    }
    out
}

fn push_escaped(c: char, out: &mut String) {
    match c {
        '<' => out.push_str("&lt;"),
        '>' => out.push_str("&gt;"),
        '&' => out.push_str("&amp;"),
        '"' => out.push_str("&quot;"),
        '\'' => out.push_str("&#39;"),
        c => out.push(c),
    }
}

#[cfg(test)]
mod tests {
    use super::to_html;

    #[test]
    fn plain_text_stays_plain() {
        assert_eq!(to_html("hello there"), None);
    }

    #[test]
    fn formats_and_escapes() {
        assert_eq!(
            to_html("*bold* _it_ ~no~ `x<y`").as_deref(),
            Some("<b>bold</b> <i>it</i> <del>no</del> <code>x&lt;y</code>")
        );
        assert_eq!(
            to_html("2*3*4 snake_case_name").as_deref(),
            Some("2*3*4 snake_case_name")
        );
        assert_eq!(
            to_html("<script>*x*</script>").as_deref(),
            Some("&lt;script&gt;<b>x</b>&lt;/script&gt;")
        );
    }

    #[test]
    fn quotes_and_blocks() {
        assert_eq!(
            to_html("> quoted\nreply").as_deref(),
            Some("<blockquote>quoted</blockquote>reply")
        );
        assert_eq!(
            to_html("```\nfn main() {}\n```").as_deref(),
            Some("<pre>fn main() {}</pre>")
        );
    }
}
