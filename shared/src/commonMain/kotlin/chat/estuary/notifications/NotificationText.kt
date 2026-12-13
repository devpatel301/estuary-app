package chat.estuary.notifications

import chat.estuary.core.MessageBody
import chat.estuary.resources.Res
import chat.estuary.resources.notification_spoiler
import chat.estuary.ui.common.htmlToAnnotatedString
import chat.estuary.ui.common.load
import chat.estuary.ui.common.messageBodyUiText
import org.jetbrains.compose.resources.getString

/** The formatted (HTML) text of a message, if it has one. */
val MessageBody.notificationHtml: String?
    get() = when (this) {
        is MessageBody.Text -> html
        is MessageBody.Emote -> html
        is MessageBody.Notice -> html
        else -> null
    }

/**
 * A message's HTML made ready for a notification: spoilers hidden behind "Spoiler", custom emoji
 * and inline images as their text, code as `<tt>`, list items with bullets.
 */
suspend fun prepareNotificationHtml(html: String): String {
    val spoiler = getString(Res.string.notification_spoiler).escapeHtml()
    return html
        .replace(SPOILER) { "<i>$spoiler</i>" }
        .replace(IMAGE_WITH_ALT) { it.groupValues[1] }
        .replace(IMAGE, "")
        .replace(CODE_OPEN, "<tt>")
        .replace(CODE_CLOSE, "</tt>")
        .replace(LIST_ITEM) { "${it.value}• " }
}

/** A message as plain notification text, for systems whose notifications have no formatting. */
suspend fun plainNotificationText(body: MessageBody): String {
    val text = body.notificationHtml
        ?.let { htmlToAnnotatedString(prepareNotificationHtml(it), null, null).text }
        ?.takeIf { it.isNotBlank() }
        ?: messageBodyUiText(body).load()
    return text.trim().collapseBlankLines()
}

/** At most one blank line in a row. */
fun String.collapseBlankLines(): String = replace(BLANK_LINES, "\n\n")

private fun String.escapeHtml(): String =
    replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

// [\s\S]: any character, newlines too (DOT_MATCHES_ALL is JVM-only).
private val SPOILER = Regex("""<span[^>]*data-mx-spoiler[^>]*>[\s\S]*?</span>""", RegexOption.IGNORE_CASE)
private val IMAGE_WITH_ALT = Regex("""<img[^>]*?\salt="([^"]*)"[^>]*>""", RegexOption.IGNORE_CASE)
private val IMAGE = Regex("""<img[^>]*>""", RegexOption.IGNORE_CASE)
private val CODE_OPEN = Regex("""<(code|pre)(\s[^>]*)?>""", RegexOption.IGNORE_CASE)
private val CODE_CLOSE = Regex("""</(code|pre)>""", RegexOption.IGNORE_CASE)
private val LIST_ITEM = Regex("""<li(\s[^>]*)?>""", RegexOption.IGNORE_CASE)
private val BLANK_LINES = Regex("""\n{3,}""")
