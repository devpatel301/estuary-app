package chat.estuary.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import java.util.Locale

/**
 * Where the character before [offset] in [text] starts: a whole character as the user sees it
 * (an emoji with its skin tone, a flag, a letter with its accents), for deleting one.
 */
expect fun previousCharacterStart(text: String, offset: Int): Int

/**
 * Lets the keyboard send GIFs and stickers into [content] (the composer), as URIs to [onImage]:
 * Android keyboards such as Gboard do; elsewhere [content] is shown as it is. The keyboard is told
 * the text is [text], which is what the editor holds rather than what it draws.
 */
@Composable
expect fun AcceptKeyboardImages(onImage: (String) -> Unit, text: () -> String, modifier: Modifier = Modifier, content: @Composable () -> Unit)

/** Whether the system's fonts can draw [emoji] (newer emoji are left out where they can't). */
expect fun canShowEmoji(emoji: String): Boolean

/** The Unicode name of [codePoint] ("GRINNING FACE"), for searching emoji by name. */
expect fun unicodeName(codePoint: Int): String?

/** Country [code]'s name in English and in the user's language ("Germany Deutschland"). */
fun countryNames(code: String): String {
    val country = Locale.Builder().setRegion(code).build()
    return "${country.getDisplayCountry(Locale.ENGLISH)} ${country.displayCountry}"
}

/** Text drawn with the system's own emoji font (on Android: no EmojiCompat replacement). */
expect val systemEmojiStyle: PlatformTextStyle?

/**
 * The system's colour emoji font, where text in the system's font has to ask for it: Linux, where
 * the older emoji can otherwise come from another font that has them as outlines (DejaVu Sans).
 * `null` where emoji come in colour anyway.
 */
expect val systemEmojiFont: FontFamily?

/** Whether one character as the user sees it ([cluster]) is an emoji, and nothing else. */
expect fun isEmojiCluster(cluster: String): Boolean

/**
 * Asks keyboards not to learn from what is typed in [content]'s text fields while [enabled]: no
 * personalised suggestions, nothing added to their dictionaries (Android's
 * IME_FLAG_NO_PERSONALIZED_LEARNING; keyboards may ignore it). Elsewhere [content] as it is.
 */
@Composable
expect fun IncognitoKeyboard(enabled: Boolean, content: @Composable () -> Unit)

/**
 * [content] (a rich-text editor) pasting copied HTML as it is, without the header Windows' clipboard
 * puts before it, which showed as text. Elsewhere [content] as it is.
 */
@Composable
expect fun PlainHtmlClipboard(content: @Composable () -> Unit)
