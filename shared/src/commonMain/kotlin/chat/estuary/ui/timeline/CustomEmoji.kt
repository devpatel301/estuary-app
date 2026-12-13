package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import chat.estuary.core.ImagePack
import chat.estuary.core.PackImage
import chat.estuary.resources.*
import chat.estuary.ui.media.rememberAvatarPath
import org.jetbrains.compose.resources.stringResource

/** A custom emoji in a Matrix message (`<img data-mx-emoticon>` of an image pack). */
data class CustomEmoji(
    /** `mxc://` URL. */
    val url: String,
    /** Its `:shortcode:`. */
    val alt: String,
    /** Width / height. */
    val aspect: Float = 1f,
)

/** How tall custom emoji are in text, in em. */
private const val EMOJI_EM = 1.3f

/** The inline content id of custom emoji number [index] of a message. */
fun emojiContentId(index: Int) = "custom-emoji-$index"

/** The pictures of a message's custom [emoji], drawn inline at text height. */
fun emojiPictures(emoji: List<CustomEmoji>, accountId: String): Map<String, InlineTextContent> =
    emoji.withIndex().associate { (index, item) ->
        emojiContentId(index) to InlineTextContent(
            Placeholder((EMOJI_EM * item.aspect).em, EMOJI_EM.em, PlaceholderVerticalAlign.TextCenter),
        ) { CustomEmojiPicture(item, accountId) }
    }

@Composable
fun CustomEmojiPicture(emoji: CustomEmoji, accountId: String) {
    val file = rememberAvatarPath(accountId, emoji.url)
    if (file != null) {
        coil3.compose.AsyncImage(
            model = file,
            contentDescription = emoji.alt,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * The custom emoji of the image packs [load] finds (Matrix), by pack, for the composer's emoji
 * panel; [onPick] adds one to the message.
 */
@Composable
fun CustomEmojiGrid(
    accountId: String,
    load: suspend () -> List<ImagePack>,
    onPick: (PackImage) -> Unit,
    /** Only emoji whose shortcode or description contains this. */
    query: String = "",
) {
    var packs by remember { mutableStateOf<List<ImagePack>?>(null) }
    LaunchedEffect(Unit) {
        packs = loadPacks(load).filter { pack -> pack.images.any { it.isEmoticon } }
    }
    val list = packs
    when {
        list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        list.isEmpty() -> Text(
            stringResource(Res.string.custom_emoji_none),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(24.dp),
        )
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(48.dp),
            contentPadding = PaddingValues(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            list.filter { pack -> pack.images.any { it.isEmoticon && matchesQuery(it, query) } }.forEach { pack ->
                item(key = "pack:" + pack.id, span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        pack.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                }
                items(
                    pack.images
                        .filter { it.isEmoticon && matchesQuery(it, query) }
                        .distinctBy { it.shortcode },
                    key = { pack.id + "\n" + it.shortcode },
                ) { image ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onPick(image) }
                            .padding(6.dp),
                    ) {
                        PackImagePicture(image, accountId, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** Whether a custom emoji's shortcode or description contains [query] (any case). */
private fun matchesQuery(image: PackImage, query: String): Boolean {
    val words = query.trim().lowercase().split(' ').filter(String::isNotEmpty)
    if (words.isEmpty()) return true
    val text = (image.shortcode + " " + image.body.orEmpty()).lowercase()
    return words.all { it in text }
}
