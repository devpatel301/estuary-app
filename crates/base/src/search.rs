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
pub const TOKENIZER: &str = "unicode61 remove_diacritics 2";

/// Marks around matched words in `snippet()` output: private-use characters, which don't occur in
/// message text.
pub const MATCH_START: char = '\u{E000}';
pub const MATCH_END: char = '\u{E001}';

/// Words of context in a snippet.
const SNIPPET_WORDS: u32 = 12;

/// A message search, as each network runs it.
#[derive(Debug, Clone)]
pub struct MessageQuery {
    /// FTS5 query from [`match_expression`].
    pub expression: String,
    /// The words searched for ([`search_words`]), for a network to widen the search with (a
    /// WhatsApp mention is written by number: a word naming someone also finds their number).
    pub words: Vec<String>,
    /// Only messages older than this (Unix milliseconds), for the next page.
    pub before_ms: Option<i64>,
    /// At most this many matches, newest first.
    pub limit: u32,
    /// Only in this chat.
    pub chat_id: Option<String>,
}

/// One message matching a [`MessageQuery`].
#[derive(Debug, Clone, PartialEq)]
pub struct MessageMatch {
    pub chat_id: String,
    pub event_id: String,
    pub sender_id: String,
    pub sender_name: Option<String>,
    pub is_own: bool,
    pub timestamp_ms: i64,
    pub snippet: Vec<TextSpan>,
}

/// Turns what the user typed into an FTS5 query: every word has to occur, as the start of a word
/// ("hel wor" finds "Hello world"). `None` when there is nothing to search for.
pub fn match_expression(input: &str) -> Option<String> {
    let terms: Vec<String> = search_words(input).iter().map(|word| prefix(word)).collect();
    (!terms.is_empty()).then(|| terms.join(" "))
}

/// The words of what the user typed that can match something.
pub fn search_words(input: &str) -> Vec<String> {
    input
        .split_whitespace()
        // Punctuation alone has no tokens; FTS5 rejects an empty phrase.
        .filter(|word| word.chars().any(char::is_alphanumeric))
        .map(ToOwned::to_owned)
        .collect()
}

/// An FTS5 phrase matching words that start with `word`.
fn prefix(word: &str) -> String {
    format!("\"{}\"*", word.replace('"', "\"\""))
}

/// Like [`match_expression`] for `words`, where each word may also be matched by any of its
/// `alternatives` (whole words, such as the numbers of the people a name fits).
pub fn expression_with_alternatives(words: &[String], alternatives: &[Vec<String>]) -> String {
    words
        .iter()
        .enumerate()
        .map(|(i, word)| {
            let others = alternatives.get(i).map(Vec::as_slice).unwrap_or_default();
            if others.is_empty() {
                return prefix(word);
            }
            let mut any = vec![prefix(word)];
            any.extend(
                others
                    .iter()
                    .map(|other| format!("\"{}\"", other.replace('"', "\"\""))),
            );
            format!("({})", any.join(" OR "))
        })
        .collect::<Vec<_>>()
        .join(" AND ")
}

/// SQL for the snippet of the first column of FTS5 table `table`, to be read by
/// [`snippet_spans`].
pub fn snippet_sql(table: &str) -> String {
    format!(
        "snippet({table}, 0, char({}), char({}), '…', {SNIPPET_WORDS})",
        u32::from(MATCH_START),
        u32::from(MATCH_END)
    )
}

/// Splits a snippet from [`snippet_sql`] into plain and highlighted parts, on one line.
pub fn snippet_spans(snippet: &str) -> Vec<TextSpan> {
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
pub fn fold(text: &str) -> String {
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
    fn alternatives_widen_each_word() {
        let words = vec!["ali".to_owned(), "lunch".to_owned()];
        let alternatives = [vec!["15550001".to_owned()], Vec::new()];
        assert_eq!(
            expression_with_alternatives(&words, &alternatives),
            r#"("ali"* OR "15550001") AND "lunch"*"#
        );
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(&format!(
            "CREATE VIRTUAL TABLE t USING fts5(body, tokenize = '{TOKENIZER}');
             INSERT INTO t (body) VALUES ('@15550001 lunch?'), ('lunch alone'), ('ali lunch');"
        ))
        .unwrap();
        let found: i64 = conn
            .query_row(
                "SELECT count(*) FROM t WHERE t MATCH ?1",
                [expression_with_alternatives(&words, &alternatives)],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(found, 2);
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
