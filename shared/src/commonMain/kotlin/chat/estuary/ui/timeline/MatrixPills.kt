package chat.estuary.ui.timeline

import chat.estuary.app.AppServices
import chat.estuary.platform.elapsedRealtimeMillis
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.em
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.EstuaryCore
import chat.estuary.core.RoomReference
import chat.estuary.ui.common.InitialsAvatar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a Matrix link points at, as far as the account can tell. */
data class MatrixReference(
    /** The person's or room's name. */
    val name: String?,
    val avatarUrl: String?,
    /** Rooms: the room's ID (for links with an alias, once resolved). */
    val roomId: String? = null,
    /** Messages the user can read: who sent it and how it starts. */
    val senderId: String? = null,
    val senderName: String? = null,
    val senderAvatarUrl: String? = null,
    val excerpt: String? = null,
)

/**
 * Names, pictures and excerpts for the Matrix links in messages, looked up once per app run.
 * Lookups of rooms the user can't see (or done offline) are tried again after a while.
 */
object MatrixReferences {
    private const val RETRY_MS = 5 * 60_000L

    /** Read in composition, so links update when their lookup finishes. Written on the main thread. */
    private val found = mutableStateMapOf<String, MatrixReference>()

    /** When each link was last looked up (main thread only). */
    private val asked = HashMap<String, Long>()

    private fun key(chat: ChatRef, link: MatrixLink): String = when (link) {
        // People are shown as they appear in the chat the link is in.
        is MatrixLink.User -> "${chat.accountId}\n${chat.id}\n${link.userId}"
        is MatrixLink.Room -> "${chat.accountId}\n${link.target}"
        is MatrixLink.Event -> "${chat.accountId}\n${link.room}\n${link.eventId}"
    }

    /** What is known about [link], seen from [chat]. */
    fun peek(chat: ChatRef, link: MatrixLink): MatrixReference? = found[key(chat, link)]

    /** Looks [link] up, unless that's known or was tried lately. Call on the main thread. */
    fun request(app: AppServices, chat: ChatRef, link: MatrixLink) {
        val key = key(chat, link)
        if (found[key]?.name != null) return
        val now = elapsedRealtimeMillis()
        val last = asked[key]
        if (last != null && now - last < RETRY_MS) return
        asked[key] = now
        app.appScope.launch {
            val reference = try {
                lookup(app.core.get(), chat, link)
            } catch (_: CoreException) {
                null
            } ?: return@launch
            withContext(Dispatchers.Main) { found[key] = reference }
        }
    }

    private suspend fun lookup(core: EstuaryCore, chat: ChatRef, link: MatrixLink): MatrixReference = when (link) {
        is MatrixLink.User -> core.matrixPersonReference(chat, link.userId).let {
            MatrixReference(name = it.name?.takeIf(String::isNotBlank), avatarUrl = it.avatarUrl)
        }
        is MatrixLink.Room -> room(core.matrixRoomReference(chat.accountId, link.target, null, link.via))
        is MatrixLink.Event -> room(core.matrixRoomReference(chat.accountId, link.room, link.eventId, link.via))
    }

    private fun room(room: RoomReference) = MatrixReference(
        name = room.name?.takeIf(String::isNotBlank),
        avatarUrl = room.avatarUrl,
        roomId = room.roomId,
        senderId = room.senderId,
        senderName = room.senderName?.takeIf(String::isNotBlank),
        senderAvatarUrl = room.senderAvatarUrl,
        excerpt = room.excerpt?.takeIf(String::isNotBlank),
    )
}

/**
 * A Matrix link to show as a reference, and the text of its `<a>` when it had its own.
 * [written]: an ID written out in the text, shown as a reference only once it's found.
 */
data class PillSource(val link: MatrixLink, val anchorText: String?, val written: Boolean = false)

/** What a pill opens: a Matrix link, or a WhatsApp person or group a message mentions. */
sealed interface PillLink {
    data class Matrix(val link: MatrixLink) : PillLink

    data class WhatsApp(val mention: WhatsAppMention) : PillLink
}

/** A reference shown as a pill: a small picture and [label]. */
data class Pill(
    val link: PillLink,
    val label: String,
    val avatarName: String,
    val avatarId: String,
    val avatarUrl: String?,
)

/** The words pills are made of (string resources). */
data class PillTexts(
    val message: String,
    val room: String,
    /** "Message in %1$s" */
    val messageIn: String,
    /** "Message from %1$s" */
    val messageFrom: String,
    /** "%1$s: “%2$s”" */
    val withExcerpt: String,
)

/** Longest excerpt of a linked message shown in its pill. */
private const val PILL_EXCERPT_CHARS = 60

/** How [source] shows in a message of [chat] (null outside a chat), given what's [known] about it. */
fun pillFor(source: PillSource, known: MatrixReference?, chat: ChatRef?, texts: PillTexts): Pill {
    val ownText = source.anchorText?.trim()?.takeIf { it.isNotEmpty() }
    return when (val link = source.link) {
        is MatrixLink.User -> {
            val label = known?.name ?: ownText ?: link.userId
            Pill(PillLink.Matrix(link), label, label, link.userId, known?.avatarUrl)
        }
        is MatrixLink.Room -> {
            val label = known?.name ?: ownText ?: link.target.takeIf { it.startsWith('#') } ?: texts.room
            Pill(PillLink.Matrix(link), label, label, known?.roomId ?: link.target, known?.avatarUrl)
        }
        is MatrixLink.Event -> {
            val sameRoom = chat != null && (link.room == chat.id || known?.roomId == chat.id)
            val sender = known?.senderName ?: known?.senderId
            val roomName = known?.name ?: link.room.takeIf { it.startsWith('#') }
            val base = when {
                sameRoom && sender != null -> texts.messageFrom.format(sender)
                !sameRoom && roomName != null -> texts.messageIn.format(roomName)
                else -> texts.message
            }
            val excerpt = known?.excerpt?.let {
                if (it.length > PILL_EXCERPT_CHARS) it.take(PILL_EXCERPT_CHARS).trimEnd() + "…" else it
            }
            val label = if (excerpt != null) texts.withExcerpt.format(base, excerpt) else base
            val senderId = known?.senderId
            if (sameRoom && senderId != null) {
                Pill(PillLink.Matrix(link), label, sender ?: label, senderId, known.senderAvatarUrl)
            } else {
                Pill(PillLink.Matrix(link), label, roomName ?: label, known?.roomId ?: link.room, known?.avatarUrl)
            }
        }
    }
}

/** The inline content id of pill number [index] of a message. */
fun pillContentId(index: Int) = "matrix-pill-$index"

/** The pictures of a message's [pills] (`null`: not shown as a pill), drawn inline before their labels. */
fun pillPictures(pills: List<Pill?>, accountId: String?): Map<String, InlineTextContent> =
    pills.withIndex().mapNotNull { (index, pill) ->
        pill ?: return@mapNotNull null
        pillContentId(index) to InlineTextContent(
            Placeholder(1.25.em, 1.25.em, PlaceholderVerticalAlign.TextCenter),
        ) { PillPicture(pill, accountId) }
    }.toMap()

@Composable
private fun PillPicture(pill: Pill, accountId: String?) {
    BoxWithConstraints {
        InitialsAvatar(
            name = pill.avatarName,
            id = pill.avatarId,
            size = maxWidth,
            shape = CircleShape,
            avatarUrl = pill.avatarUrl,
            accountId = accountId,
        )
    }
}
