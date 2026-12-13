package chat.estuary.ui.timeline

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.app.LocalApp
import org.jetbrains.compose.resources.stringResource
import chat.estuary.resources.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import chat.estuary.core.CoreException
import chat.estuary.core.ImagePack
import chat.estuary.core.MatrixRoomSuggestion
import chat.estuary.core.Mention
import chat.estuary.core.PackImage
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.media.rememberAvatarPath
import kotlinx.coroutines.delay

// References typed in the composer, besides "@" mentions: in Matrix chats "#" for the account's
// rooms and spaces and ":" for custom emoji of the image packs, passed to the core as [Mention]s
// (sent as links and images); everywhere ":" for standard emoji by shortcode, typed in as emoji.

/** The "#word" being typed at the end of [text] (without the "#"), if any. */
fun roomQuery(text: String): String? {
    val hash = text.lastIndexOf('#')
    if (hash < 0 || hash < text.lastIndexOf('@')) return null
    if (hash > 0 && !text[hash - 1].isWhitespace()) return null
    val query = text.substring(hash + 1)
    // "# Title" is a Markdown heading; "#room:server" is written out in full.
    if (query.firstOrNull()?.isWhitespace() == true) return null
    return query.takeIf { it.length <= 32 && '\n' !in it && ':' !in it && it.count { c -> c == ' ' } <= 1 }
}

/** The ":word" (at least two characters) being typed at the end of the text, if any. */
fun shortcodeQuery(text: String): String? {
    val colon = text.lastIndexOf(':')
    if (colon < 0 || colon < text.lastIndexOf('@') || colon < text.lastIndexOf('#')) return null
    if (colon > 0 && !text[colon - 1].isWhitespace()) return null
    val query = text.substring(colon + 1)
    return query.takeIf { it.length in 2..32 && it.all { c -> c.isLetterOrDigit() || c in "_-+" } }
}

/** The custom emoji of [packs] whose shortcode contains [query]: those starting with it first. */
fun matchingEmoji(packs: List<ImagePack>, query: String, limit: Int = 30): List<PackImage> {
    val wanted = query.lowercase()
    return packs.asSequence()
        .flatMap { it.images.asSequence() }
        .filter { it.isEmoticon && it.shortcode.lowercase().contains(wanted) }
        .distinctBy { it.shortcode }
        .sortedBy { if (it.shortcode.lowercase().startsWith(wanted)) 0 else 1 }
        .take(limit)
        .toList()
}

/** The text a custom emoji stands for in a message. */
fun shortcodeText(image: PackImage) = ":${image.shortcode}:"

/** What's suggested for the "#" or ":" being typed. */
data class ReferenceSuggestions(
    val rooms: List<MatrixRoomSuggestion> = emptyList(),
    val emoji: List<PackImage> = emptyList(),
    /** Standard emoji by shortcode (both networks). */
    val standard: List<StandardEmoji> = emptyList(),
) {
    val isEmpty: Boolean get() = rooms.isEmpty() && emoji.isEmpty() && standard.isEmpty()
}

/** Picking a suggestion: the text from [start] (the "#" or ":") becomes [replacement]; [mention] goes along. */
data class ReferencePick(val start: Int, val replacement: String, val mention: Mention?)

/**
 * The picks of [suggestions] in the order they show (rooms, emoji, custom emoji), for [text] up
 * to the cursor: what ↑, ↓ and Enter go through.
 */
fun referencePicks(suggestions: ReferenceSuggestions, text: String): List<ReferencePick?> =
    suggestions.rooms.map { pickOf(it, text) } +
        suggestions.standard.map { pickOf(it, text) } +
        suggestions.emoji.map { pickOf(it, text) }

private fun pickOf(emoji: StandardEmoji, text: String): ReferencePick? =
    text.lastIndexOf(':').takeIf { it >= 0 }?.let { ReferencePick(it, emoji.emoji, null) }

private fun pickOf(image: PackImage, text: String): ReferencePick? =
    text.lastIndexOf(':').takeIf { it >= 0 }?.let {
        val code = shortcodeText(image)
        ReferencePick(it, "$code ", Mention(image.url, code))
    }

private fun pickOf(room: MatrixRoomSuggestion, text: String): ReferencePick? =
    text.lastIndexOf('#').takeIf { it >= 0 }?.let {
        val label = "#" + room.name
        ReferencePick(it, "$label ", Mention(room.canonicalAlias ?: room.roomId, label))
    }

/**
 * Suggestions for [text] (the composer's) in a chat of [accountId]: standard emoji for ":", and
 * when [enabled] (Matrix) rooms and spaces for "#" and custom emoji of [packs] for ":" too.
 */
@Composable
fun rememberReferenceSuggestions(
    text: String,
    accountId: String,
    enabled: Boolean,
    packs: (suspend () -> List<ImagePack>)?,
): ReferenceSuggestions {
    val app = LocalApp.current
    var suggestions by remember { mutableStateOf(ReferenceSuggestions()) }
    // Loaded once, when the first ":" is typed.
    var loadedPacks by remember(accountId) { mutableStateOf<List<ImagePack>?>(null) }
    val rooms = if (enabled) roomQuery(text) else null
    val shortcode = shortcodeQuery(text)
    LaunchedEffect(rooms, shortcode, accountId) {
        when {
            rooms != null -> {
                delay(150)
                val found = try {
                    app.core.get().matrixRoomSuggestions(accountId, rooms, 20u)
                } catch (_: CoreException) {
                    emptyList()
                }
                suggestions = ReferenceSuggestions(rooms = found)
            }
            shortcode != null -> {
                delay(150)
                val custom = if (enabled && packs != null) {
                    matchingEmoji(loadedPacks ?: loadPacks(packs).also { loadedPacks = it }, shortcode)
                } else {
                    emptyList()
                }
                suggestions = ReferenceSuggestions(emoji = custom, standard = EmojiShortcodes.search(shortcode))
            }
            else -> suggestions = ReferenceSuggestions()
        }
    }
    return if (rooms == null && shortcode == null) ReferenceSuggestions() else suggestions
}

/** The image packs (each once), or none if they can't be loaded. */
suspend fun loadPacks(packs: suspend () -> List<ImagePack>): List<ImagePack> = try {
    packs().distinctBy { it.id }
} catch (_: CoreException) {
    emptyList()
}

/**
 * The [suggestions] above the composer, for [text] (the composer's, up to the cursor), to [onPick].
 */
@Composable
fun ReferenceSuggestionList(
    suggestions: ReferenceSuggestions,
    text: String,
    accountId: String,
    onPick: (ReferencePick) -> Unit,
    /** The row the keyboard is on (in [referencePicks]' order). */
    highlighted: Int? = null,
) {
    if (suggestions.isEmpty) return
    val rooms = suggestions.rooms.size
    val standard = suggestions.standard.size
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        val list = rememberLazyListState()
        LaunchedEffect(highlighted) { highlighted?.let { list.animateScrollToItem(it) } }
        LazyColumn(Modifier.heightIn(max = 220.dp), state = list) {
            items(rooms, key = { "room:" + suggestions.rooms[it].roomId }) { i ->
                val room = suggestions.rooms[i]
                RoomSuggestionRow(room, accountId, Modifier.highlighted(highlighted == i)) { pickOf(room, text)?.let(onPick) }
            }
            items(standard, key = { "standard:" + suggestions.standard[it].emoji }) { i ->
                val emoji = suggestions.standard[i]
                StandardEmojiRow(emoji, Modifier.highlighted(highlighted == rooms + i)) { pickOf(emoji, text)?.let(onPick) }
            }
            items(suggestions.emoji.size, key = { "emoji:" + suggestions.emoji[it].shortcode }) { i ->
                val image = suggestions.emoji[i]
                EmojiSuggestionRow(image, accountId, Modifier.highlighted(highlighted == rooms + standard + i)) {
                    pickOf(image, text)?.let(onPick)
                }
            }
        }
    }
}

@Composable
private fun RoomSuggestionRow(room: MatrixRoomSuggestion, accountId: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().then(modifier).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        InitialsAvatar(
            room.name,
            room.roomId,
            size = 32.dp,
            shape = if (room.isSpace) RoundedCornerShape(8.dp) else null,
            avatarUrl = room.avatarUrl,
            accountId = accountId,
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(room.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                room.canonicalAlias ?: stringResource(if (room.isSpace) Res.string.reference_space else Res.string.reference_room),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EmojiSuggestionRow(image: PackImage, accountId: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().then(modifier).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        PackImagePicture(image, accountId, Modifier.size(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(shortcodeText(image), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
    }
}

@Composable
private fun StandardEmojiRow(emoji: StandardEmoji, modifier: Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().then(modifier).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(emoji.emoji, fontSize = 22.sp, modifier = Modifier.width(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(":${emoji.shortcode}:", style = MaterialTheme.typography.bodyLarge, maxLines = 1)
    }
}

/** A pack image (custom emoji or sticker), once loaded. */
@Composable
fun PackImagePicture(image: PackImage, accountId: String, modifier: Modifier = Modifier) {
    val file = rememberAvatarPath(accountId, image.url)
    if (file != null) {
        coil3.compose.AsyncImage(
            model = file,
            contentDescription = shortcodeText(image),
            contentScale = ContentScale.Fit,
            modifier = modifier,
        )
    } else {
        Spacer(modifier)
    }
}
