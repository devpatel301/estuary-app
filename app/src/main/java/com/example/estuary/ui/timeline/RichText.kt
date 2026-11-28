package com.example.estuary.ui.timeline

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration

/**
 * A message's text: its formatting when it has some ([html], already sanitized by the core to a
 * safe subset of tags; nothing here can run scripts), otherwise plain [text] with clickable web
 * links.
 */
@Composable
fun MessageText(
    text: String,
    html: String?,
    style: TextStyle,
    color: Color = Color.Unspecified,
    fontStyle: FontStyle? = null,
    prefix: String = "",
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val annotated = remember(text, html, linkColor, prefix) {
        val links = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        val body = if (html != null) {
            AnnotatedString.fromHtml(forAndroid(html), linkStyles = links)
        } else {
            linkify(text, links)
        }
        if (prefix.isEmpty()) body else AnnotatedString(prefix) + body
    }
    Text(annotated, style = style, color = color, fontStyle = fontStyle)
}

/**
 * A message's text for a one- or two-line preview: formatted like in the chat, but links are not
 * clickable (the whole row is), and line breaks become spaces.
 */
fun previewText(prefix: String, text: String, html: String?): AnnotatedString {
    if (html == null) return AnnotatedString(prefix + text.replace('\n', ' '))
    val flat = forAndroid(html)
        .replace(ANCHOR, "")
        .replace(BREAKS, " ")
        .replace(BLOCKS, " ")
    val formatted = AnnotatedString.fromHtml(flat)
    // Paragraph ends can still come out as line breaks: flatten them too (same length, so the
    // styles stay where they were).
    return AnnotatedString(prefix) +
        AnnotatedString(formatted.text.replace('\n', ' '), formatted.spanStyles)
}

private val ANCHOR = Regex("""</?a\b[^>]*>""", RegexOption.IGNORE_CASE)
private val BREAKS = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val BLOCKS = Regex("""</?(p|div|blockquote|ul|ol|li|h[1-6])\b[^>]*>""", RegexOption.IGNORE_CASE)

/**
 * Adapts the HTML to what Android's HTML reader understands: monospace for code, line breaks in
 * preformatted blocks, and inline images (custom emoji) as their alt text.
 */
private fun forAndroid(html: String): String = html
    .replace(PRE) { match -> "<tt>" + match.groupValues[1].trimEnd('\n').replace("\n", "<br>") + "</tt><br>" }
    .replace("<code>", "<tt>")
    .replace("</code>", "</tt>")
    .replace(IMG) { match -> ALT.find(match.value)?.groupValues?.get(1).orEmpty() }

private val PRE = Regex("""(?s)<pre[^>]*>(.*?)</pre>""")
private val IMG = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
private val ALT = Regex("""\balt="([^"]*)"""", RegexOption.IGNORE_CASE)

/** Web links (http, https, www.) in plain text, made clickable. */
private val URL = Regex("""\b(?:https?://|www\.)[^\s<>"]+[^\s<>"'.,;:!?)\]}]""", RegexOption.IGNORE_CASE)

private fun linkify(text: String, styles: TextLinkStyles): AnnotatedString = buildAnnotatedString {
    append(text)
    for (match in URL.findAll(text)) {
        val url = if (match.value.startsWith("www.", ignoreCase = true)) "https://${match.value}" else match.value
        addLink(LinkAnnotation.Url(url, styles), match.range.first, match.range.last + 1)
    }
}
