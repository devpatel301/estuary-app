package chat.estuary.ui.timeline

import chat.estuary.ui.emoji.EmojiSearchField
import androidx.compose.runtime.mutableStateOf
import android.icu.text.BreakIterator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import chat.estuary.R
import chat.estuary.core.ImagePack
import chat.estuary.core.PackImage
import chat.estuary.ui.emoji.EmojiGrid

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
                CustomEmojiGrid(accountId, stickers!!, onCustomEmoji!!, query = query)
            } else if (tab == 1 && stickers != null) {
                StickerGrid(accountId, stickers, onSticker)
            } else if (tab == 1 && recentStickers != null) {
                RecentStickerGrid(accountId, recentStickers)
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
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text(stringResource(R.string.composer_emoji_tab)) })
                Spacer(Modifier.padding(start = 6.dp))
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text(stringResource(R.string.attach_stickers)) })
            }
            if (stickers != null && onCustomEmoji != null) {
                Spacer(Modifier.padding(start = 6.dp))
                FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text(stringResource(R.string.custom_emoji_tab)) })
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onBackspace) {
                Icon(
                    painterResource(R.drawable.ic_backspace),
                    stringResource(R.string.composer_backspace),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Inserts [text] at the cursor (replacing a selection) and puts the cursor after it. */
fun TextFieldState.insertAtCursor(text: String) = edit {
    val start = selection.min
    replace(start, selection.max, text)
    selection = TextRange(start + text.length)
}

/** Deletes the selection, or the character (a whole emoji, with its modifiers) before the cursor. */
fun TextFieldState.deleteBeforeCursor() = edit {
    if (!selection.collapsed) {
        val start = selection.min
        replace(start, selection.max, "")
        selection = TextRange(start)
        return@edit
    }
    val end = selection.start
    if (end == 0) return@edit
    val characters = BreakIterator.getCharacterInstance().apply { setText(asCharSequence().toString()) }
    val start = characters.preceding(end).takeIf { it != BreakIterator.DONE } ?: (end - 1)
    replace(start, end, "")
    selection = TextRange(start)
}

/** Labels of the formatting items in the text selection menu. */
class FormatLabels(val bold: String, val italic: String, val strikethrough: String, val monospace: String)

@Composable
fun rememberFormatLabels() = FormatLabels(
    bold = stringResource(R.string.format_bold),
    italic = stringResource(R.string.format_italic),
    strikethrough = stringResource(R.string.format_strikethrough),
    monospace = stringResource(R.string.format_monospace),
)

private data object BoldItem
private data object ItalicItem
private data object StrikethroughItem
private data object MonospaceItem

/**
 * Adds Bold, Italic, Strikethrough and Monospace to the menu that appears over selected text,
 * written the way the network formats (WhatsApp's markers, else Markdown).
 */
fun Modifier.formattingMenu(state: TextFieldState, whatsApp: Boolean, labels: FormatLabels): Modifier =
    appendTextContextMenuComponents {
        if (state.selection.collapsed) return@appendTextContextMenuComponents
        separator()
        item(BoldItem, labels.bold) {
            state.wrapSelection(if (whatsApp) "*" else "**")
            close()
        }
        item(ItalicItem, labels.italic) {
            state.wrapSelection(if (whatsApp) "_" else "*")
            close()
        }
        item(StrikethroughItem, labels.strikethrough) {
            state.wrapSelection(if (whatsApp) "~" else "~~")
            close()
        }
        item(MonospaceItem, labels.monospace) {
            state.wrapSelection("`")
            close()
        }
        separator()
    }
