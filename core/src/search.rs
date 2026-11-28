//! Full-text message search, shared by the networks' message indexes.
//!
//! Every account keeps the text of its messages in an SQLite FTS5 table next to its other data
//! (WhatsApp: in `messages.db`; Matrix: `search.db`, filled from the SDK's event cache). The text
//! is stored unencrypted, like the rest of the app's own databases, so it can be searched. A
//! search runs on every account's index and [`crate::inbox`] merges the results, newest first.
//!
//! Matching is by word prefix, ignoring case and accents: "cafe sto" finds "Café Stories". Scripts
//! written without spaces between words (Chinese, Japanese, Thai) only match at the start of a
//! run of text.

use unicode_normalization::{UnicodeNormalization, char::is_combining_mark};

use crate::api::types::TextSpan;

/// FTS5 tokenizer for message text: Unicode words, case- and accent-insensitive. The migrations
/// spell it out (SQL can't take a constant); tests check they match.
#[cfg(test)]
pub(crate) const TOKENIZER: &str = "unicode61 remove_diacritics 2";

/// Marks around matched words in `snippet()` output: private-use characters, which don't occur in
/// message text.
const MATCH_START: char = '\u{E000}';
const MATCH_END: char = '\u{E001}';

/// Words of context in a snippet.
const SNIPPET_WORDS: u32 = 12;

/// A message search, as each network runs it.
#[derive(Debug, Clone)]
pub(crate) struct MessageQuery {
    /// FTS5 query from [`match_expression`].
    pub(crate) expression: String,
    /// Only messages older than this (Unix milliseconds), for the next page.
    pub(crate) before_ms: Option<i64>,
    /// At most this many matches, newest first.
    pub(crate) limit: u32,
    /// Only in this chat.
    pub(crate) chat_id: Option<String>,
}

/// One message matching a [`MessageQuery`].
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct MessageMatch {
    pub(crate) chat_id: String,
    pub(crate) event_id: String,
    pub(crate) sender_id: String,
    pub(crate) sender_name: Option<String>,
    pub(crate) is_own: bool,
    pub(crate) timestamp_ms: i64,
    pub(crate) snippet: Vec<TextSpan>,
}

/// Turns what the user typed into an FTS5 query: every word has to occur, as the start of a word
/// ("hel wor" finds "Hello world"). `None` when there is nothing to search for.
pub(crate) fn match_expression(input: &str) -> Option<String> {
    let terms: Vec<String> = input
        .split_whitespace()
        // Punctuation alone has no tokens; FTS5 rejects an empty phrase.
        .filter(|word| word.chars().any(char::is_alphanumeric))
        .map(|word| format!("\"{}\"*", word.replace('"', "\"\"")))
        .collect();
    (!terms.is_empty()).then(|| terms.join(" "))
}

/// SQL for the snippet of the first column of FTS5 table `table`, to be read by
/// [`snippet_spans`].
pub(crate) fn snippet_sql(table: &str) -> String {
    format!(
        "snippet({table}, 0, char({}), char({}), '…', {SNIPPET_WORDS})",
        u32::from(MATCH_START),
        u32::from(MATCH_END)
    )
}

/// Splits a snippet from [`snippet_sql`] into plain and highlighted parts, on one line.
pub(crate) fn snippet_spans(snippet: &str) -> Vec<TextSpan> {
    let mut spans = Vec::new();
    let mut text = String::new();
    let mut highlighted = false;
    for c in snippet.chars() {
        match c {
            MATCH_START | MATCH_END => {
                if !text.is_empty() {
                    spans.push(TextSpan {
                        text: std::mem::take(&mut text),
                        highlighted,
                    });
                }
                highlighted = c == MATCH_START;
            }
            '\r' => {}
            '\n' => text.push(' '),
            c => text.push(c),
        }
    }
    if !text.is_empty() {
        spans.push(TextSpan { text, highlighted });
    }
    spans
}

/// Lowercase without accents ("Zoë" → "zoe"), for substring matching of names.
pub(crate) fn fold(text: &str) -> String {
    text.to_lowercase()
        .nfd()
        .filter(|c| !is_combining_mark(*c))
        .collect()
}

#[cfg(test)]
mod tests {
    use rusqlite::Connection;

    use super::*;

    fn span(text: &str, highlighted: bool) -> TextSpan {
        TextSpan {
            text: text.to_owned(),
            highlighted,
        }
    }

    #[test]
    fn expressions_are_word_prefixes_and_escaped() {
        assert_eq!(match_expression("  "), None);
        assert_eq!(match_expression("?! -"), None);
        assert_eq!(
            match_expression("hel \"wor"),
            Some(r#""hel"* """wor"*"#.to_owned())
        );
    }

    #[test]
    fn snippets_split_into_spans() {
        let snippet =
            format!("…say {MATCH_START}hello{MATCH_END} to\nthe {MATCH_START}world{MATCH_END}");
        assert_eq!(
            snippet_spans(&snippet),
            [
                span("…say ", false),
                span("hello", true),
                span(" to the ", false),
                span("world", true),
            ]
        );
    }

    #[test]
    fn folds_case_and_accents() {
        assert_eq!(fold("Zoë CAFÉ"), "zoe cafe");
    }

    #[test]
    fn fts_matches_prefixes_ignoring_case_and_accents() {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(&format!(
            "CREATE VIRTUAL TABLE t USING fts5(body, tokenize = '{TOKENIZER}');
             INSERT INTO t (body) VALUES ('Café Stories tonight'), ('nothing here');"
        ))
        .unwrap();
        let expression = match_expression("cafe STO").unwrap();
        let snippet: String = conn
            .query_row(
                &format!("SELECT {} FROM t WHERE t MATCH ?1", snippet_sql("t")),
                [expression],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(
            snippet_spans(&snippet),
            [
                span("Café", true),
                span(" ", false),
                span("Stories", true),
                span(" tonight", false),
            ]
        );
    }
}
