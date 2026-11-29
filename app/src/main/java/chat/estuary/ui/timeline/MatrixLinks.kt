package chat.estuary.ui.timeline

import androidx.compose.runtime.staticCompositionLocalOf
import java.io.ByteArrayOutputStream

/** Something a Matrix link points at: a person, a room, or a message in a room. */
sealed interface MatrixLink {
    data class User(val userId: String) : MatrixLink

    /** [target]: a room alias (`#room:server`) or ID (`!id`). */
    data class Room(val target: String, val via: List<String> = emptyList()) : MatrixLink {
        /** What `startChat` takes to open (or join) the room, keeping the link's [via] servers. */
        fun address(): String = roomAddress(target, via)
    }

    data class Event(val room: String, val eventId: String, val via: List<String> = emptyList()) : MatrixLink {
        /** What `startChat` takes to open (or join) the message's room, keeping [via]. */
        fun address(): String = roomAddress(room, via)
    }
}

private fun roomAddress(target: String, via: List<String>): String =
    if (via.isEmpty()) target else matrixToLink(target, via = via)

/** Opens a [MatrixLink] in the app; `false` when it can't (it then opens like a web link). */
fun interface MatrixLinkHandler {
    fun open(link: MatrixLink): Boolean
}

/** The chat screen provides one; elsewhere Matrix links open in the browser. */
val LocalMatrixLinks = staticCompositionLocalOf<MatrixLinkHandler?> { null }

/**
 * Reads a link to a person, room or message: `https://matrix.to/#/…` (IDs percent-encoded or
 * not, with `?via=` servers), `matrix:` URIs, and Element-style web client links
 * (`https://app.element.io/#/room/…`, `#/user/…`). `null` for anything else.
 */
fun parseMatrixLink(url: String): MatrixLink? {
    val link = url.trim()
    val colon = link.indexOf(':')
    if (colon <= 0) return null
    val rest = link.substring(colon + 1)
    return when (link.substring(0, colon).lowercase()) {
        "matrix" -> parseMatrixUri(rest)
        "https", "http" -> parseWebLink(rest)
        else -> null
    }
}

/** `//matrix.to/#/<id>[/<event>][?via=…]`, or a web client's `//host/#/room/<id>[/<event>]`. */
private fun parseWebLink(rest: String): MatrixLink? {
    if (!rest.startsWith("//")) return null
    val hash = rest.indexOf('#')
    if (hash < 0) return null
    val host = rest.substring(2, hash)
        .substringBefore('/')
        .substringBefore('?')
        .substringAfterLast('@')
        .substringBefore(':')
        .lowercase()
    val fragment = rest.substring(hash + 1).removePrefix("/")
    if (host == "matrix.to" || host == "www.matrix.to") return fromRoute(fragment)
    // Element Web and its forks link to `#/room/<room>[/<event>]` and `#/user/<user>`.
    return when {
        fragment.startsWith("room/") -> fromRoute(fragment.removePrefix("room/"))?.takeIf { it !is MatrixLink.User }
        fragment.startsWith("user/") -> fromRoute(fragment.removePrefix("user/")) as? MatrixLink.User
        else -> null
    }
}

/** `<id>[/<event>][?via=…]`, each ID with its sigil and maybe percent-encoded. */
private fun fromRoute(route: String): MatrixLink? {
    val via = viaOf(route.substringAfter('?', ""))
    val parts = route.substringBefore('?').split('/').filter { it.isNotEmpty() }.map(::percentDecode)
    val id = parts.firstOrNull() ?: return null
    val event = parts.getOrNull(1)
    return when {
        parts.size > 2 -> null
        event == null && isUserId(id) -> MatrixLink.User(id)
        event == null && isRoomTarget(id) -> MatrixLink.Room(id, via)
        event != null && isRoomTarget(id) && isEventId(event) -> MatrixLink.Event(id, event, via)
        else -> null
    }
}

/** `matrix:u/user:server`, `matrix:r/alias:server`, `matrix:roomid/id[/e/event]` (MSC2312). */
private fun parseMatrixUri(rest: String): MatrixLink? {
    val withoutFragment = rest.substringBefore('#')
    val via = viaOf(withoutFragment.substringAfter('?', ""))
    var path = withoutFragment.substringBefore('?')
    if (path.startsWith("//")) path = path.removePrefix("//").substringAfter('/', "")
    val parts = path.split('/').filter { it.isNotEmpty() }.map(::percentDecode)
    if (parts.size != 2 && parts.size != 4) return null
    val event = if (parts.size == 4) {
        if (parts[2] != "e" && parts[2] != "event") return null
        "\$" + parts[3]
    } else {
        null
    }
    val room = { target: String ->
        when {
            !isRoomTarget(target) -> null
            event == null -> MatrixLink.Room(target, via)
            isEventId(event) -> MatrixLink.Event(target, event, via)
            else -> null
        }
    }
    return when (parts[0].lowercase()) {
        "u", "user" -> ("@" + parts[1]).takeIf { event == null && isUserId(it) }?.let { MatrixLink.User(it) }
        "r", "room" -> room("#" + parts[1])
        "roomid" -> room("!" + parts[1])
        else -> null
    }
}

private fun viaOf(query: String): List<String> = query.split('&')
    .filter { it.startsWith("via=") }
    .map { percentDecode(it.removePrefix("via=")) }
    .filter { it.isNotBlank() }

private fun isPlainId(id: String) = id.length in 2..255 && id.none { it.isWhitespace() }

private fun isUserId(id: String) = id.startsWith('@') && isPlainId(id) && id.indexOf(':') > 1

/** A room alias (`#name:server`) or ID (`!opaque`, with `:server` before room version 12). */
private fun isRoomTarget(id: String) = isPlainId(id) && when (id[0]) {
    '#' -> id.indexOf(':') > 1
    '!' -> true
    else -> false
}

private fun isEventId(id: String) = id.startsWith('$') && isPlainId(id)

/** Percent-decodes `%XX` sequences as UTF-8 (`+` stays a plus: it's in some event IDs). */
internal fun percentDecode(text: String): String {
    if ('%' !in text) return text
    val out = ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        if (text[i] == '%' && i + 2 < text.length) {
            val high = Character.digit(text[i + 1], 16)
            val low = Character.digit(text[i + 2], 16)
            if (high >= 0 && low >= 0) {
                out.write(high * 16 + low)
                i += 3
                continue
            }
        }
        val end = if (Character.isHighSurrogate(text[i]) && i + 1 < text.length) i + 2 else i + 1
        val bytes = text.substring(i, end).toByteArray(Charsets.UTF_8)
        out.write(bytes, 0, bytes.size)
        i = end
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

/**
 * A `https://matrix.to/#/…` link to [id] (a user, room ID or alias), or to message [eventId] of
 * room [id], with [via] servers. IDs are encoded like other clients do (only what would break the
 * link), so links stay readable.
 */
fun matrixToLink(id: String, eventId: String? = null, via: List<String> = emptyList()): String = buildString {
    append("https://matrix.to/#/")
    appendEncoded(id)
    if (eventId != null) {
        append('/')
        appendEncoded(eventId)
    }
    via.forEachIndexed { index, server ->
        append(if (index == 0) "?via=" else "&via=")
        appendEncoded(server)
    }
}

private const val HEX = "0123456789ABCDEF"

private fun StringBuilder.appendEncoded(part: String) {
    for (byte in part.toByteArray(Charsets.UTF_8)) {
        val b = byte.toInt() and 0xFF
        if (b <= 0x20 || b >= 0x7F || b.toChar() in "\"#%&<>?`{}/\\") {
            append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
        } else {
            append(b.toChar())
        }
    }
}

/** A link to message [eventId] of room [roomId], as Matrix clients show references. */
fun messagePermalink(roomId: String, eventId: String, via: String?): String =
    matrixToLink(roomId, eventId, listOfNotNull(via))

/** The server part of a Matrix ID (`@me:example.org` → `example.org`). */
fun serverOf(matrixId: String): String? = matrixId.substringAfter(':', "").takeIf { it.isNotEmpty() }
