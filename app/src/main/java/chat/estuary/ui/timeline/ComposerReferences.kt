package chat.estuary.ui.timeline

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CoreException
import chat.estuary.core.ImagePack
import chat.estuary.core.MatrixRoomSuggestion
import chat.estuary.core.Mention
import chat.estuary.core.PackImage
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.media.rememberAvatarFile
import kotlinx.coroutines.delay

// References typed in the Matrix composer, besides "@" mentions: "#" for the account's rooms and
// spaces, ":" for custom emoji of the image packs. Both are passed to the core as [Mention]s,
// which sends them as links (rooms) or images (emoji).

/** The "#word" being typed at the end of the text (without the "#"), if any. */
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
)

/**
 * Suggestions for [text] (the composer's) in a Matrix chat of [accountId]: rooms and spaces for
 * "#", custom emoji of [packs] for ":". Nothing when not [enabled].
 */
@Composable
fun rememberReferenceSuggestions(
    text: String,
    accountId: String,
    enabled: Boolean,
    packs: (suspend () -> List<ImagePack>)?,
): ReferenceSuggestions {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    var suggestions by remember { mutableStateOf(ReferenceSuggestions()) }
    // Loaded once, when the first ":" is typed.
    var loadedPacks by remember(accountId) { mutableStateOf<List<ImagePack>?>(null) }
    val rooms = if (enabled) roomQuery(text) else null
    val shortcode = if (enabled && packs != null) shortcodeQuery(text) else null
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
            shortcode != null && packs != null -> {
                delay(150)
                val all = loadedPacks ?: loadPacks(packs).also { loadedPacks = it }
                suggestions = ReferenceSuggestions(emoji = matchingEmoji(all, shortcode))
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
 * The [suggestions] above the composer. [onPick] gets the composer's new text (the "#…" or
 * ":…" being typed replaced) and the reference to send with it.
 */
@Composable
fun ReferenceSuggestionList(
    suggestions: ReferenceSuggestions,
    text: String,
    accountId: String,
    onPick: (String, Mention) -> Unit,
) {
    if (suggestions.rooms.isEmpty() && suggestions.emoji.isEmpty()) return
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    ) {
        LazyColumn(Modifier.heightIn(max = 220.dp)) {
            items(suggestions.rooms, key = { "room:" + it.roomId }) { room ->
                RoomSuggestionRow(room, accountId) {
                    val hash = text.lastIndexOf('#')
                    if (hash < 0) return@RoomSuggestionRow
                    val label = "#" + room.name
                    onPick(text.substring(0, hash) + label + " ", Mention(room.canonicalAlias ?: room.roomId, label))
                }
            }
            items(suggestions.emoji, key = { "emoji:" + it.shortcode }) { image ->
                EmojiSuggestionRow(image, accountId) {
                    val colon = text.lastIndexOf(':')
                    if (colon < 0) return@EmojiSuggestionRow
                    val code = shortcodeText(image)
                    onPick(text.substring(0, colon) + code + " ", Mention(image.url, code))
                }
            }
        }
    }
}

@Composable
private fun RoomSuggestionRow(room: MatrixRoomSuggestion, accountId: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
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
                room.canonicalAlias ?: stringResource(if (room.isSpace) R.string.reference_space else R.string.reference_room),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EmojiSuggestionRow(image: PackImage, accountId: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        PackImagePicture(image, accountId, Modifier.size(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(shortcodeText(image), style = MaterialTheme.typography.bodyLarge, maxLines = 1)
    }
}

/** A pack image (custom emoji or sticker), once loaded. */
@Composable
fun PackImagePicture(image: PackImage, accountId: String, modifier: Modifier = Modifier) {
    val file = rememberAvatarFile(accountId, image.url)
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
