package chat.estuary.ui.timeline

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.NetworkKind

/**
 * A message's text: its formatting when it has some ([html], already sanitized by the core to a
 * safe subset of tags; nothing here can run scripts), otherwise plain [text] with clickable web
 * links. In a Matrix chat, links to people, rooms and messages show as references ("pills") with
 * their names and pictures, like other Matrix clients show them. In a WhatsApp chat, mentions of
 * people and groups (named by the core) show as pills the same way.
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
    val context = LocalContext.current
    val bubbleChat = LocalBubbleExtras.current?.chat
    // Names and pictures are looked up for the Matrix chat being shown.
    val chat = bubbleChat?.takeIf { matrixLinks != null && it.network == NetworkKind.MATRIX }
    // WhatsApp mentions come named; their pills open the person's profile or the group.
    val whatsAppChat = bubbleChat?.takeIf { it.network == NetworkKind.WHATS_APP }
    val mentionState = remember { WhatsAppMentionState() }
    val texts = PillTexts(
        message = stringResource(R.string.link_pill_message),
        room = stringResource(R.string.link_pill_room),
        messageIn = stringResource(R.string.link_pill_message_in),
        messageFrom = stringResource(R.string.link_pill_message_from),
        withExcerpt = stringResource(R.string.link_pill_excerpt),
    )
    val parsed = remember(text, html, matrixLinks != null, chat != null, whatsAppChat != null) {
        parseLinks(text, html, pillify = matrixLinks != null, matrixChat = chat != null, whatsApp = whatsAppChat != null)
    }
    if (chat != null && parsed.sources.isNotEmpty()) {
        LaunchedEffect(parsed, chat) {
            val app = context.applicationContext as EstuaryApplication
            parsed.sources.forEach { MatrixReferences.request(app, chat, it.link) }
        }
    }
    // Read here, so the pills update when their lookups finish.
    val known = parsed.sources.map { source -> chat?.let { MatrixReferences.peek(it, source.link) } }
    val pills = remember(parsed, known, chat, texts) {
        parsed.mentionPills ?: parsed.sources.mapIndexed { index, source ->
            // IDs written out become pills once found; until then (or if never) clickable IDs.
            if (source.written && known[index]?.name == null) null else pillFor(source, known[index], chat, texts)
        }
    }
    // Quotes: muted text with a bar along their start (Quotes.kt).
    val quoteColor = (if (color != Color.Unspecified) color else LocalContentColor.current).copy(alpha = 0.72f)
    val barColor = linkColor.copy(alpha = 0.6f)
    val annotated = remember(parsed, pills, linkColor, prefix, matrixLinks, whatsAppChat, quoteColor) {
        val styles = LinkStyles(
            web = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
            id = TextLinkStyles(SpanStyle(color = linkColor, fontWeight = FontWeight.Medium)),
            pill = TextLinkStyles(
                SpanStyle(color = linkColor, fontWeight = FontWeight.Medium, background = linkColor.copy(alpha = 0.12f)),
            ),
        )
        val openUrl = { url: String -> runCatching { uriHandler.openUri(url) }.let { } }
        // Matrix links (people, rooms, messages) and WhatsApp mentions open in the app; the rest
        // in the browser.
        val open: (PillLink, String?) -> Unit = { link, url ->
            val opened = when (link) {
                is PillLink.Matrix -> matrixLinks?.open(link.link) == true
                is PillLink.WhatsApp -> whatsAppChat?.let { chat ->
                    val app = context.applicationContext as EstuaryApplication
                    openWhatsAppMention(app, chat, link.mention, mentionState)
                    true
                } == true
            }
            if (!opened && url != null) openUrl(url)
        }
        val listener = LinkInteractionListener { annotation ->
            val url = (annotation as? LinkAnnotation.Url)?.url ?: return@LinkInteractionListener
            val link = parseMatrixLink(url)
            if (link == null || matrixLinks?.open(link) != true) openUrl(url)
        }
        val body = if (parsed.html != null) {
            renderHtml(parsed.html, parsed.anchors, pills, styles, listener, open)
        } else {
            linkify(text, parsed.tokens, pills, styles, matrixLinks != null, open)
        }
        val quoted = body.withQuotes(quoteColor)
        if (prefix.isEmpty()) quoted else AnnotatedString(prefix) + quoted
    }
    val accountId = chat?.accountId ?: whatsAppChat?.accountId
    val pictures = remember(pills, parsed, accountId) {
        val emoji = if (accountId != null) emojiPictures(parsed.emoji, accountId) else emptyMap()
        pillPictures(pills, accountId) + emoji
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        annotated,
        style = style,
        color = color,
        fontStyle = fontStyle,
        inlineContent = pictures,
        onTextLayout = { layout = it },
        modifier = Modifier.quoteBars(annotated, { layout }, barColor),
    )
    if (whatsAppChat != null) WhatsAppMentionSheet(whatsAppChat, mentionState)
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

/** Custom emoji of an image pack (MSC2545), and the attributes read from them. */
private val EMOTICON = Regex("""<img\b[^>]*\bdata-mx-emoticon\b[^>]*>""", RegexOption.IGNORE_CASE)
private val SRC = Regex("""\bsrc\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
private val WIDTH = Regex("""\bwidth\s*=\s*"?(\d+)""", RegexOption.IGNORE_CASE)
private val HEIGHT = Regex("""\bheight\s*=\s*"?(\d+)""", RegexOption.IGNORE_CASE)

/** Marks a custom emoji in HTML (an `<annotation>` attribute, read back as a string annotation). */
private const val EMOJI_KEY = "estuaryemoji"

/**
 * [html] with its custom emoji (`<img data-mx-emoticon src="mxc://…">`) replaced by marks where
 * their pictures go, and the emoji in order. Other images are left as they are.
 */
internal fun markEmoji(html: String): Pair<String, List<CustomEmoji>> {
    val emoji = mutableListOf<CustomEmoji>()
    val marked = EMOTICON.replace(html) { match ->
        val tag = match.value
        val url = SRC.find(tag)?.groupValues?.get(1)?.let(::decodeEntities)
        if (url == null || !url.startsWith("mxc://")) return@replace tag
        val alt = ALT.find(tag)?.groupValues?.get(1)?.let(::decodeEntities).orEmpty()
        val width = WIDTH.find(tag)?.groupValues?.get(1)?.toFloatOrNull()
        val height = HEIGHT.find(tag)?.groupValues?.get(1)?.toFloatOrNull()
        val aspect = if (width != null && height != null && width > 0f && height > 0f) {
            (width / height).coerceIn(0.5f, 3f)
        } else {
            1f
        }
        emoji += CustomEmoji(url, alt, aspect)
        "<annotation $EMOJI_KEY=\"${emoji.size - 1}\">$PICTURE_TEXT</annotation>"
    }
    return marked to emoji
}

/**
 * Whether a Matrix ID written out is worth looking up (to show it as a pill): its server has a
 * domain name, so "@10:30" isn't.
 */
internal fun isLookupWorthy(id: String): Boolean {
    val host = id.substringAfter(':', "").substringBefore(':')
    return host.contains('.') || host == "localhost"
}

/** Marks an `<a>` this file made from a Matrix ID written out in the text. */
private const val WRITTEN_ATTRIBUTE = "data-estuary-written"
private val WRITTEN = Regex("""\b$WRITTEN_ATTRIBUTE\b""")

/** Web links (http, https, www.) in plain text, made clickable. */
private val URL = Regex("""\b(?:https?://|www\.)[^\s<>"]+[^\s<>"'.,;:!?)\]}]""", RegexOption.IGNORE_CASE)

/** Matrix IDs written out: `@person:server`, `#room:server`. */
private val MATRIX_ID = Regex("""(?<![\w@#/:.])[@#][A-Za-z0-9._=\-/+]+:[A-Za-z0-9.\-]+(?::\d+)?""")

/** A whole `<a …>…</a>` element of sanitized HTML (attributes, content). */
private val ANCHOR_ELEMENT = Regex("""<a\b([^>]*)>(.*?)</a\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val HREF = Regex("""\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
private val TAG = Regex("""<[^>]*>""")
private val ENTITY = Regex("""&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);""")
private val NAMED_ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0")

/** Marks a pill in HTML (an `<annotation>` attribute, read back as a string annotation). */
private const val PILL_KEY = "estuarypill"
private const val PILL_TAG = "matrix-pill"

/** Where a pill's picture goes, and the narrow spaces padding it. */
private const val PICTURE_TEXT = "\uFFFD"
private const val PILL_GAP = "\u202F"

/** Compose's annotation for inline content (as `appendInlineContent` adds), to add one to existing text. */
private const val INLINE_CONTENT_TAG = "androidx.compose.foundation.text.inlineContent"

private class LinkStyles(val web: TextLinkStyles, val id: TextLinkStyles, val pill: TextLinkStyles)

/**
 * A web link or written-out Matrix ID in plain text, at [start] until [end]. [isPill]: shown as a
 * pill (written-out IDs only once found).
 */
private class Token(
    val start: Int,
    val end: Int,
    val raw: String,
    val url: String?,
    val link: MatrixLink?,
    val isPill: Boolean,
    val written: Boolean,
)

/**
 * An `<a>` element of the HTML (at [start] until [end]) to show as a pill; [written]: made from
 * a Matrix ID written out in the text (a pill only once found).
 */
private class PillAnchor(
    val start: Int,
    val end: Int,
    val href: String?,
    val link: PillLink,
    val ownText: String?,
    val written: Boolean,
)

/** Where a message's links and custom emoji are, found once per message. */
private class ParsedLinks(
    val html: String?,
    val anchors: List<PillAnchor>,
    val tokens: List<Token>,
    val emoji: List<CustomEmoji>,
    /** WhatsApp mentions: their pills, one per anchor (named already: nothing to look up). */
    val mentionPills: List<Pill>? = null,
) {
    /** The Matrix links shown as pills, in order. */
    val sources: List<PillSource> = when {
        mentionPills != null -> emptyList()
        html != null -> anchors.mapNotNull { anchor ->
            (anchor.link as? PillLink.Matrix)?.let { PillSource(it.link, anchor.ownText, anchor.written) }
        }
        else -> tokens.mapNotNull { token -> token.link?.takeIf { token.isPill }?.let { PillSource(it, null, token.written) } }
    }
}

/**
 * [pillify]: show Matrix links as pills. [matrixChat]: the message is in a Matrix chat, where
 * Matrix IDs written out become pills too once found, and custom emoji show as pictures.
 * [whatsApp]: the message is in a WhatsApp chat, where mentions show as pills.
 */
private fun parseLinks(text: String, html: String?, pillify: Boolean, matrixChat: Boolean, whatsApp: Boolean = false): ParsedLinks {
    if (html != null) {
        val (withEmoji, emoji) = if (matrixChat) markEmoji(html) else html to emptyList()
        // Quotes are marked first, so the pills' and links' places are found in the final HTML.
        val prepared = markHtmlQuotes(autolinkHtml(forAndroid(withEmoji), written = pillify && matrixChat))
        if (whatsApp) {
            val mentions = mentionAnchors(prepared)
            return ParsedLinks(prepared, mentions.map { it.first }, emptyList(), emoji, mentions.map { it.second.pill() })
        }
        return ParsedLinks(prepared, if (pillify) pillAnchors(prepared) else emptyList(), emptyList(), emoji)
    }
    return ParsedLinks(null, emptyList(), tokenize(text, pillify, written = pillify && matrixChat), emptyList())
}

/**
 * [html] with web links written in its text (outside links and code) made into `<a>` elements,
 * so they are clickable, and matrix.to links among them become pills like any other. With
 * [written], Matrix IDs written out (`@person:server`, `#room:server`) become links too, marked
 * as such.
 */
internal fun autolinkHtml(html: String, written: Boolean): String {
    val out = StringBuilder(html.length + 64)
    var inLink = 0
    var inCode = 0
    var at = 0
    fun text(until: Int) {
        val part = html.substring(at, until)
        if (inLink > 0 || inCode > 0) {
            out.append(part)
        } else {
            out.append(autolinkText(part, written))
        }
    }
    for (tag in TAG.findAll(html)) {
        text(tag.range.first)
        val closing = tag.value.startsWith("</")
        val name = TAG_NAME.find(tag.value)?.groupValues?.get(1)?.lowercase()
        val step = if (closing) -1 else if (tag.value.endsWith("/>")) 0 else 1
        when (name) {
            "a" -> inLink = (inLink + step).coerceAtLeast(0)
            "tt", "code", "pre" -> inCode = (inCode + step).coerceAtLeast(0)
        }
        out.append(tag.value)
        at = tag.range.last + 1
    }
    text(html.length)
    return out.toString()
}

private val TAG_NAME = Regex("""^</?\s*([A-Za-z0-9]+)""")

/** Web links (and with [written], Matrix IDs worth looking up) in a piece of HTML text, as `<a>`. */
private fun autolinkText(part: String, written: Boolean): String {
    if (!written) return URL.replace(part) { match -> "<a href=\"${match.value}\">${match.value}</a>" }
    val matches = (URL.findAll(part).map { it to true } + MATRIX_ID.findAll(part).map { it to false })
        .sortedBy { it.first.range.first }
        .toList()
    if (matches.isEmpty()) return part
    val out = StringBuilder(part.length + 64 * matches.size)
    var at = 0
    for ((match, isUrl) in matches) {
        if (match.range.first < at) continue
        out.append(part, at, match.range.first)
        val raw = match.value
        when {
            isUrl -> out.append("<a href=\"").append(raw).append("\">").append(raw).append("</a>")
            isLookupWorthy(raw) -> out.append("<a href=\"").append(matrixToLink(raw)).append("\" ")
                .append(WRITTEN_ATTRIBUTE).append("=\"1\">").append(raw).append("</a>")
            else -> out.append(raw)
        }
        at = match.range.last + 1
    }
    out.append(part, at, part.length)
    return out.toString()
}

/** [written]: Matrix IDs written out become pills once found. */
private fun tokenize(text: String, pillify: Boolean, written: Boolean): List<Token> {
    val matches = (URL.findAll(text).map { it to true } + MATRIX_ID.findAll(text).map { it to false })
        .sortedBy { it.first.range.first }
        .toList()
    val tokens = mutableListOf<Token>()
    var at = 0
    for ((match, isUrl) in matches) {
        if (match.range.first < at) continue
        val raw = match.value
        val url = if (!isUrl) null else if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
        val link = when {
            url != null -> parseMatrixLink(url)
            raw.startsWith('@') -> MatrixLink.User(raw)
            else -> MatrixLink.Room(raw)
        }
        val isPill = if (url != null) pillify && link != null else written && isLookupWorthy(raw)
        tokens += Token(match.range.first, match.range.last + 1, raw, url, link, isPill, written = url == null)
        at = match.range.last + 1
    }
    return tokens
}

/**
 * The anchors of [html] to show as pills. Like Element: links to people and rooms always (named
 * after them), links to messages only when the link's text is the link itself (not words of the
 * sender's choosing).
 */
private fun pillAnchors(html: String): List<PillAnchor> = ANCHOR_ELEMENT.findAll(html).mapNotNull { match ->
    val href = HREF.find(match.groupValues[1])
        ?.let { decodeEntities(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
        ?: return@mapNotNull null
    val link = parseMatrixLink(href) ?: return@mapNotNull null
    val text = decodeEntities(TAG.replace(match.groupValues[2], "")).trim()
    val isLinkText = text.isEmpty() || text == href || parseMatrixLink(text) != null || text == idOf(link)
    if (link is MatrixLink.Event && !isLinkText) return@mapNotNull null
    val written = WRITTEN.containsMatchIn(match.groupValues[1])
    PillAnchor(match.range.first, match.range.last + 1, href, PillLink.Matrix(link), text.takeUnless { isLinkText }, written)
}.toList()

/** Marks the core puts on a WhatsApp mention's `<a>`: who or what it is, and a group that's one of the user's chats. */
private val MENTION = Regex("""\bdata-wa-mention\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
private val MENTION_CHAT = Regex("""\bdata-wa-chat\b""", RegexOption.IGNORE_CASE)

/** The `<a>` elements of [html] that the core made of WhatsApp mentions, with the mentions. */
private fun mentionAnchors(html: String): List<Pair<PillAnchor, WhatsAppMention>> = ANCHOR_ELEMENT.findAll(html).mapNotNull { match ->
    val attributes = match.groupValues[1]
    val jid = MENTION.find(attributes)?.let { decodeEntities(it.groupValues[1]) }?.takeIf { '@' in it }
        ?: return@mapNotNull null
    val href = HREF.find(attributes)?.let { decodeEntities(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
    val text = decodeEntities(TAG.replace(match.groupValues[2], "")).trim()
    val name = text.removePrefix("@").trim().ifEmpty { jid.substringBefore('@') }
    val mention = WhatsAppMention(jid, name, isChat = MENTION_CHAT.containsMatchIn(attributes))
    PillAnchor(match.range.first, match.range.last + 1, href, PillLink.WhatsApp(mention), text, written = false) to mention
}.toList()

private fun idOf(link: MatrixLink) = when (link) {
    is MatrixLink.User -> link.userId
    is MatrixLink.Room -> link.target
    is MatrixLink.Event -> link.eventId
}

/**
 * [html] with its [anchors] shown as [pills]: each becomes the pill's picture and label, which
 * open the link in the app (an ID written out without a pill yet stays a clickable ID). Custom
 * emoji marked by [markEmoji] get their pictures' places. The rest of the formatting stays as it
 * is.
 */
private fun renderHtml(
    html: String,
    anchors: List<PillAnchor>,
    pills: List<Pill?>,
    styles: LinkStyles,
    listener: LinkInteractionListener,
    open: (PillLink, String?) -> Unit,
): AnnotatedString {
    val hasEmoji = html.contains(EMOJI_KEY)
    if (anchors.isEmpty() && !hasEmoji) {
        return AnnotatedString.fromHtml(html, linkStyles = styles.web, linkInteractionListener = listener)
    }
    val marked = StringBuilder(html.length + 64 * anchors.size)
    var at = 0
    anchors.forEachIndexed { index, anchor ->
        val pill = pills.getOrNull(index)
        // Written-out IDs are Matrix links: until found, they show as clickable IDs.
        val writtenId = (anchor.link as? PillLink.Matrix)?.link?.takeIf { anchor.written }?.let(::idOf)
        if (pill == null && writtenId == null) return@forEachIndexed
        marked.append(html, at, anchor.start)
            .append("<annotation ").append(PILL_KEY).append("=\"").append(index).append("\">")
        if (pill != null) {
            marked.append(PILL_GAP).append(PICTURE_TEXT).append(PILL_GAP)
                .append(escapeHtml(pill.label)).append(PILL_GAP)
        } else {
            marked.append(escapeHtml(writtenId.orEmpty()))
        }
        marked.append("</annotation>")
        at = anchor.end
    }
    marked.append(html, at, html.length)
    val formatted = AnnotatedString.fromHtml(marked.toString(), linkStyles = styles.web, linkInteractionListener = listener)
    val builder = AnnotatedString.Builder(formatted)
    for (range in formatted.getStringAnnotations(PILL_KEY, 0, formatted.length)) {
        val index = range.item.toIntOrNull() ?: continue
        val anchor = anchors.getOrNull(index) ?: continue
        val pill = pills.getOrNull(index)
        if (pill == null) {
            builder.addLink(LinkAnnotation.Clickable("matrix", styles.id) { open(anchor.link, anchor.href) }, range.start, range.end)
            continue
        }
        builder.addLink(LinkAnnotation.Clickable(PILL_TAG, styles.pill) { open(pill.link, anchor.href) }, range.start, range.end)
        val picture = formatted.text.indexOf(PICTURE_TEXT, range.start)
        if (picture >= 0 && picture < range.end) {
            builder.addStringAnnotation(INLINE_CONTENT_TAG, pillContentId(index), picture, picture + PICTURE_TEXT.length)
        }
    }
    if (hasEmoji) {
        for (range in formatted.getStringAnnotations(EMOJI_KEY, 0, formatted.length)) {
            val index = range.item.toIntOrNull() ?: continue
            val picture = formatted.text.indexOf(PICTURE_TEXT, range.start)
            if (picture >= 0 && picture < range.end) {
                builder.addStringAnnotation(INLINE_CONTENT_TAG, emojiContentId(index), picture, picture + PICTURE_TEXT.length)
            }
        }
    }
    return builder.toAnnotatedString()
}

/**
 * Plain text with clickable links. With [pillify] (a Matrix chat), matrix.to links show as
 * [pills] (the person, room or message they point at), and written-out IDs are clickable too
 * (pills once found).
 */
private fun linkify(
    text: String,
    tokens: List<Token>,
    pills: List<Pill?>,
    styles: LinkStyles,
    pillify: Boolean,
    open: (PillLink, String?) -> Unit,
): AnnotatedString = buildAnnotatedString {
    var at = 0
    var pillIndex = 0
    for (token in tokens) {
        append(text, at, token.start)
        val link = token.link
        val pill = if (token.isPill) pills.getOrNull(pillIndex++) else null
        when {
            pill != null -> {
                val index = pillIndex - 1
                withLink(LinkAnnotation.Clickable(PILL_TAG, styles.pill) { open(pill.link, token.url) }) {
                    append(PILL_GAP)
                    appendInlineContent(pillContentId(index), PICTURE_TEXT)
                    append(PILL_GAP)
                    append(pill.label)
                    append(PILL_GAP)
                }
            }
            link != null && pillify -> withLink(LinkAnnotation.Clickable("matrix", styles.id) { open(PillLink.Matrix(link), token.url) }) {
                append(token.raw)
            }
            token.url != null -> withLink(LinkAnnotation.Url(token.url, styles.web)) { append(token.raw) }
            else -> append(token.raw)
        }
        at = token.end
    }
    append(text, at, text.length)
}

private fun decodeEntities(text: String): String = if ('&' !in text) {
    text
} else {
    ENTITY.replace(text) { match ->
        val name = match.groupValues[1]
        val decoded = when {
            name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)?.let(::codePoint)
            name.startsWith("#") -> name.substring(1).toIntOrNull()?.let(::codePoint)
            else -> NAMED_ENTITIES[name.lowercase()]
        }
        decoded ?: match.value
    }
}

private fun codePoint(value: Int): String? =
    if (Character.isValidCodePoint(value)) String(Character.toChars(value)) else null

private fun escapeHtml(text: String) = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
