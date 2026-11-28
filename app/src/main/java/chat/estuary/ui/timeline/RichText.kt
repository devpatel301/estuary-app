package chat.estuary.ui.timeline

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import chat.estuary.R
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
    val matrixLinks = LocalMatrixLinks.current
    val uriHandler = LocalUriHandler.current
    val messageLabel = stringResource(R.string.link_message)
    val annotated = remember(text, html, linkColor, prefix, matrixLinks) {
        val links = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        val pills = TextLinkStyles(SpanStyle(color = linkColor, fontWeight = FontWeight.Medium))
        val openUrl = { url: String -> runCatching { uriHandler.openUri(url) }.let { } }
        // Matrix links (people, rooms, messages) open in the app; the rest in the browser.
        val listener = LinkInteractionListener { annotation ->
            val url = (annotation as? LinkAnnotation.Url)?.url ?: return@LinkInteractionListener
            val link = parseMatrixLink(url)
            if (link == null || matrixLinks?.open(link) != true) openUrl(url)
        }
        val body = if (html != null) {
            AnnotatedString.fromHtml(forAndroid(html), linkStyles = links, linkInteractionListener = listener)
        } else {
            linkify(text, links, pills, matrixLinks, messageLabel, openUrl)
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

/** Matrix IDs written out: `@person:server`, `#room:server`. */
private val MATRIX_ID = Regex("""(?<![\w@#/:.])[@#][A-Za-z0-9._=\-/+]+:[A-Za-z0-9.\-]+(?::\d+)?""")

/**
 * Plain text with clickable links. With [matrixLinks] (a Matrix chat), matrix.to links show as
 * the person, room or "message" they point at, and written-out IDs are clickable too.
 */
private fun linkify(
    text: String,
    styles: TextLinkStyles,
    pills: TextLinkStyles,
    matrixLinks: MatrixLinkHandler?,
    messageLabel: String,
    openUrl: (String) -> Unit,
): AnnotatedString = buildAnnotatedString {
    val tokens = (URL.findAll(text).map { it to true } + MATRIX_ID.findAll(text).map { it to false })
        .sortedBy { it.first.range.first }
        .toList()
    var at = 0
    for ((match, isUrl) in tokens) {
        if (match.range.first < at) continue
        append(text, at, match.range.first)
        val raw = match.value
        val url = if (!isUrl) null else if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
        val link = when {
            url != null -> parseMatrixLink(url)
            raw.startsWith('@') -> MatrixLink.User(raw)
            else -> MatrixLink.Room(raw)
        }
        when {
            link != null && matrixLinks != null -> {
                val label = when (link) {
                    is MatrixLink.User -> link.userId
                    is MatrixLink.Room -> link.target
                    is MatrixLink.Event -> messageLabel
                }
                withLink(
                    LinkAnnotation.Clickable("matrix", pills) {
                        if (!matrixLinks.open(link) && url != null) openUrl(url)
                    },
                ) { append(if (url != null) label else raw) }
            }
            url != null -> withLink(LinkAnnotation.Url(url, styles)) { append(raw) }
            else -> append(raw)
        }
        at = match.range.last + 1
    }
    append(text, at, text.length)
}
