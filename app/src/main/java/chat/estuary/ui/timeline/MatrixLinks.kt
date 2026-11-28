package chat.estuary.ui.timeline

import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf

/** Something a Matrix link points at: a person, a room, or a message in a room. */
sealed interface MatrixLink {
    data class User(val userId: String) : MatrixLink

    /** [target]: a room alias (`#room:server`) or ID (`!id`). */
    data class Room(val target: String, val via: List<String> = emptyList()) : MatrixLink

    data class Event(val room: String, val eventId: String, val via: List<String> = emptyList()) : MatrixLink
}

/** Opens a [MatrixLink] in the app; `false` when it can't (it then opens like a web link). */
fun interface MatrixLinkHandler {
    fun open(link: MatrixLink): Boolean
}

/** The chat screen provides one; elsewhere Matrix links open in the browser. */
val LocalMatrixLinks = staticCompositionLocalOf<MatrixLinkHandler?> { null }

/** Reads `https://matrix.to/#/…` and `matrix:` links; `null` for anything else. */
fun parseMatrixLink(url: String): MatrixLink? {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
    return when {
        uri.scheme.equals("https", true) && uri.host.equals("matrix.to", true) -> {
            // Everything is in the fragment: #/<id>[/<event>][?via=…]
            val fragment = uri.encodedFragment?.removePrefix("/") ?: return null
            val path = fragment.substringBefore('?')
            val query = fragment.substringAfter('?', "")
            val via = query.split('&').filter { it.startsWith("via=") }.map { Uri.decode(it.removePrefix("via=")) }
            val parts = path.split('/').map { Uri.decode(it) }.filter { it.isNotEmpty() }
            val id = parts.firstOrNull() ?: return null
            when {
                id.startsWith('@') -> MatrixLink.User(id)
                (id.startsWith('!') || id.startsWith('#')) && parts.size >= 2 && parts[1].startsWith('$') ->
                    MatrixLink.Event(id, parts[1], via)
                id.startsWith('!') || id.startsWith('#') -> MatrixLink.Room(id, via)
                else -> null
            }
        }
        uri.scheme.equals("matrix", true) -> {
            // matrix:u/user:server, matrix:r/alias:server, matrix:roomid/id:server[/e/event]
            val parts = uri.schemeSpecificPart.substringBefore('?').split('/')
            val via = (uri.schemeSpecificPart.substringAfter('?', ""))
                .split('&').filter { it.startsWith("via=") }.map { it.removePrefix("via=") }
            when (parts.getOrNull(0)) {
                "u" -> parts.getOrNull(1)?.let { MatrixLink.User("@$it") }
                "r" -> parts.getOrNull(1)?.let { MatrixLink.Room("#$it", via) }
                "roomid" -> parts.getOrNull(1)?.let { room ->
                    val event = parts.getOrNull(3)?.takeIf { parts.getOrNull(2) == "e" }
                    if (event != null) MatrixLink.Event("!$room", "$$event", via) else MatrixLink.Room("!$room", via)
                }
                else -> null
            }
        }
        else -> null
    }
}

/** A link to message [eventId] of room [roomId], as Matrix clients show references. */
fun messagePermalink(roomId: String, eventId: String, via: String?): String =
    "https://matrix.to/#/" + Uri.encode(roomId) + "/" + Uri.encode(eventId) +
        (via?.let { "?via=" + Uri.encode(it) } ?: "")

/** The server part of a Matrix ID (`@me:example.org` → `example.org`). */
fun serverOf(matrixId: String): String? = matrixId.substringAfter(':', "").takeIf { it.isNotEmpty() }
