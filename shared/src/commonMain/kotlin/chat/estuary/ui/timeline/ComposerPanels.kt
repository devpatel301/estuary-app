package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.resources.*
import chat.estuary.ui.emoji.EmojiSearchField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import chat.estuary.core.ImagePack
import chat.estuary.core.PackImage
import chat.estuary.ui.emoji.EmojiGrid
import com.mohamedrejeb.richeditor.model.RichTextState
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The emoji panel that takes the keyboard's place under the composer, like WhatsApp's: emoji
 * (added at the cursor) and, where the network has them, stickers (sent right away), with a
 * backspace key.
 */
@Composable
fun ComposerEmojiPanel(
    accountId: String,
    height: Dp,
    onEmoji: (String) -> Unit,
    onBackspace: () -> Unit,
    /** Loads the sticker packs; `null` when the network has none. */
    stickers: (suspend () -> List<ImagePack>)?,
    onSticker: (PackImage) -> Unit,
    /** WhatsApp: sends one of the recent stickers (shown in the Stickers tab). */
    recentStickers: SendRecentSticker? = null,
    /** WhatsApp: makes a sticker of a photo and sends it. */
    makeSticker: ((String) -> Unit)? = null,
    /** WhatsApp: sends a sticker of a pack the user added. */
    sendPackSticker: ((String) -> Unit)? = null,
    /** Matrix: adds a custom emoji of the packs to the message (the Custom tab; CustomEmoji.kt). */
    onCustomEmoji: ((PackImage) -> Unit)? = null,
    /** The search box has focus (the keyboard is up for it): the panel shrinks above it. */
    onSearching: (Boolean) -> Unit = {},
    searching: Boolean = false,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    val custom = tab == 2 && stickers != null && onCustomEmoji != null
    val emojiTab = tab == 0 || (tab == 1 && stickers == null && recentStickers == null)
    Column(Modifier.fillMaxWidth().height(height)) {
        HorizontalDivider()
        // Emoji and custom emoji can be searched.
        if (emojiTab || custom) EmojiSearchField(query, { query = it }, onFocusChange = onSearching)
        Box(Modifier.weight(1f)) {
            if (custom) {
                CustomEmojiGrid(accountId, stickers, onCustomEmoji, query = query)
            } else if (tab == 1 && stickers != null) {
                StickerGrid(accountId, stickers, onSticker)
            } else if (tab == 1 && recentStickers != null) {
                RecentStickerGrid(accountId, recentStickers, makeSticker, sendPackSticker)
            } else {
                // While searching, the results get the room the category icons took.
                EmojiGrid(onPick = onEmoji, query = query, showSections = !searching)
            }
        }
        // While searching, the results sit right above the keyboard; tabs come back after.
        if (!searching) Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        ) {
            if (stickers != null || recentStickers != null) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text(stringResource(Res.string.composer_emoji_tab)) })
                Spacer(Modifier.padding(start = 6.dp))
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text(stringResource(Res.string.attach_stickers)) })
            }
            if (stickers != null && onCustomEmoji != null) {
                Spacer(Modifier.padding(start = 6.dp))
                FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text(stringResource(Res.string.custom_emoji_tab)) })
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onBackspace) {
                Icon(
                    painterResource(Res.drawable.ic_backspace),
                    stringResource(Res.string.composer_backspace),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Labels of the formatting items in the text selection menu. */
class FormatLabels(val bold: String, val italic: String, val strikethrough: String, val monospace: String)

@Composable
fun rememberFormatLabels() = FormatLabels(
    bold = stringResource(Res.string.format_bold),
    italic = stringResource(Res.string.format_italic),
    strikethrough = stringResource(Res.string.format_strikethrough),
    monospace = stringResource(Res.string.format_monospace),
)

private data object BoldItem
private data object ItalicItem
private data object StrikethroughItem
private data object MonospaceItem

/** Adds Bold, Italic, Strikethrough and Monospace to the menu that appears over selected text. */
// Compose Multiplatform's foundation still marks the menu's items experimental.
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun Modifier.formattingMenu(state: RichTextState, labels: FormatLabels): Modifier =
    appendTextContextMenuComponents {
        if (state.selection.collapsed) return@appendTextContextMenuComponents
        separator()
        item(BoldItem, labels.bold) {
            state.toggle(TextFormat.Bold)
            close()
        }
        item(ItalicItem, labels.italic) {
            state.toggle(TextFormat.Italic)
            close()
        }
        item(StrikethroughItem, labels.strikethrough) {
            state.toggle(TextFormat.Strikethrough)
            close()
        }
        item(MonospaceItem, labels.monospace) {
            state.toggle(TextFormat.Code)
            close()
        }
        separator()
    }
