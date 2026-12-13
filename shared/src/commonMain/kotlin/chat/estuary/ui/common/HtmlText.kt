package chat.estuary.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em

/**
 * Message HTML (Matrix's formatted bodies) as styled text: the tags Matrix allows, links (with
 * [linkStyles], reported to [listener]), `<annotation key="value">` as string annotations, and
 * entities. For apps without Android's HTML parser (the desktop, the web); see [htmlToAnnotatedString].
 */
fun simpleHtmlToAnnotatedString(
    html: String,
    linkStyles: TextLinkStyles? = null,
    listener: LinkInteractionListener? = null,
): AnnotatedString {
    val out = AnnotatedString.Builder()
    // Open elements: their name and how many styles/links/annotations they pushed.
    val open = ArrayList<Pair<String, Int>>()
    var pre = 0
    var listDepth = 0
    var pendingSpace = false
    var last: Char? = null

    fun put(text: String) {
        if (text.isEmpty()) return
        out.append(text)
        last = text.last()
    }
    fun atLineStart() = last == null || last == '\n'
    fun newline() {
        if (!atLineStart()) put("\n")
        pendingSpace = false
    }
    fun text(raw: String) {
        val decoded = decodeEntities(raw)
        if (pre > 0) {
            put(decoded)
            return
        }
        val run = StringBuilder(decoded.length)
        for (c in decoded) {
            if (c.isWhitespace()) {
                pendingSpace = true
            } else {
                if (pendingSpace && !(run.isEmpty() && atLineStart())) run.append(' ')
                pendingSpace = false
                run.append(c)
            }
        }
        put(run.toString())
    }

    var i = 0
    while (i < html.length) {
        val lt = html.indexOf('<', i)
        if (lt < 0) {
            text(html.substring(i))
            break
        }
        if (lt > i) text(html.substring(i, lt))
        val gt = html.indexOf('>', lt)
        if (gt < 0) {
            text(html.substring(lt))
            break
        }
        val tag = html.substring(lt + 1, gt).trim()
        i = gt + 1
        if (tag.startsWith("!") || tag.startsWith("?")) continue
        // A space before an inline tag belongs before it (not inside the bold that follows).
        val tagName = tag.removePrefix("/").trim().substringBefore(' ').removeSuffix("/").lowercase()
        if (pendingSpace && tagName !in BLOCKS && tagName != "br" && !atLineStart()) {
            put(" ")
            pendingSpace = false
        }
        if (tag.startsWith("/")) {
            val name = tag.drop(1).trim().lowercase()
            val index = open.indexOfLast { it.first == name }
            if (index < 0) continue
            // Closes it and anything left open inside it.
            while (open.size > index) {
                val (closing, pushed) = open.removeAt(open.lastIndex)
                repeat(pushed) { out.pop() }
                when (closing) {
                    "pre" -> pre--
                    "ul", "ol" -> listDepth--
                }
                if (closing in BLOCKS) newline()
            }
            continue
        }
        val selfClosing = tag.endsWith("/")
        val body = tag.removeSuffix("/").trim()
        val name = body.substringBefore(' ').lowercase()
        val attributes = attributesOf(body.substringAfter(' ', ""))
        when (name) {
            "br" -> {
                put("\n")
                pendingSpace = false
                continue
            }
            "hr" -> {
                newline()
                continue
            }
            "img" -> {
                text(attributes["alt"] ?: attributes["title"] ?: "")
                continue
            }
        }
        if (name in BLOCKS) newline()
        var pushed = 0
        fun push(style: SpanStyle) {
            out.pushStyle(style)
            pushed++
        }
        when (name) {
            "b", "strong" -> push(SpanStyle(fontWeight = FontWeight.Bold))
            "i", "em", "cite", "dfn" -> push(SpanStyle(fontStyle = FontStyle.Italic))
            "u", "ins" -> push(SpanStyle(textDecoration = TextDecoration.Underline))
            "s", "strike", "del" -> push(SpanStyle(textDecoration = TextDecoration.LineThrough))
            "code", "tt", "kbd", "samp" -> push(SpanStyle(fontFamily = FontFamily.Monospace))
            "pre" -> {
                push(SpanStyle(fontFamily = FontFamily.Monospace))
                pre++
            }
            "sub" -> push(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.8.em))
            "sup" -> push(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.8.em))
            "small" -> push(SpanStyle(fontSize = 0.8.em))
            "big" -> push(SpanStyle(fontSize = 1.25.em))
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                val scale = listOf(1.5, 1.4, 1.3, 1.2, 1.1, 1.0)[name[1] - '1']
                push(SpanStyle(fontWeight = FontWeight.Bold, fontSize = scale.em))
            }
            "ul", "ol" -> listDepth++
            "li" -> put("  ".repeat((listDepth - 1).coerceAtLeast(0)) + "• ")
            "a" -> attributes["href"]?.let { href ->
                out.pushLink(LinkAnnotation.Url(href, linkStyles, listener))
                pushed++
            }
            "annotation" -> attributes.entries.firstOrNull()?.let { (key, value) ->
                out.pushStringAnnotation(key, value)
                pushed++
            }
        }
        // Colours (Matrix's data-mx-color, the older font color).
        (attributes["data-mx-color"] ?: attributes["color"])?.let(::colorOf)?.let { push(SpanStyle(color = it)) }
        attributes["data-mx-bg-color"]?.let(::colorOf)?.let { push(SpanStyle(background = it)) }
        if (selfClosing || name in VOID) {
            repeat(pushed) { out.pop() }
        } else {
            open += name to pushed
        }
    }
    repeat(open.sumOf { it.second }) { out.pop() }
    // No blank line at the end.
    val result = out.toAnnotatedString()
    val trimmed = result.text.trimEnd('\n').length
    return if (trimmed == result.length) result else result.subSequence(0, trimmed)
}

private val BLOCKS = setOf("p", "div", "blockquote", "pre", "ul", "ol", "li", "h1", "h2", "h3", "h4", "h5", "h6", "table", "tr", "details", "summary")
private val VOID = setOf("br", "hr", "img", "input", "meta", "link", "source", "wbr")
private val ATTRIBUTE = Regex("""([\w:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")

private fun attributesOf(text: String): Map<String, String> =
    ATTRIBUTE.findAll(text).associate { m ->
        m.groupValues[1].lowercase() to decodeEntities(m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } })
    }

private fun colorOf(value: String): Color? {
    val hex = value.trim().removePrefix("#")
    if (hex.length != 6 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return Color(0xFF000000 or hex.toLong(16))
}

private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")

/** HTML entities in [text] as the characters they stand for. */
fun decodeEntities(text: String): String = if ('&' !in text) text else ENTITY.replace(text) { m ->
    val code = m.groupValues[1]
    when {
        code.startsWith("#x") || code.startsWith("#X") -> code.drop(2).toIntOrNull(16)?.let(::codePointText)
        code.startsWith("#") -> code.drop(1).toIntOrNull()?.let(::codePointText)
        else -> NAMED[code.lowercase()]
    } ?: m.value
}

private fun codePointText(codePoint: Int): String? = when {
    codePoint < 0 || codePoint > 0x10FFFF -> null
    codePoint < 0x10000 -> codePoint.toChar().toString()
    else -> {
        val v = codePoint - 0x10000
        charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }
}

/**
 * Message HTML as styled text: Android's own HTML parser there (as the app always drew it),
 * [simpleHtmlToAnnotatedString] elsewhere.
 */
expect fun htmlToAnnotatedString(
    html: String,
    linkStyles: TextLinkStyles? = null,
    listener: LinkInteractionListener? = null,
): AnnotatedString
