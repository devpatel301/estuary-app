package chat.estuary.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.PlatformTextStyle

/**
 * Where the character before [offset] in [text] starts: a whole character as the user sees it
 * (an emoji with its skin tone, a flag, a letter with its accents), for deleting one.
 */
expect fun previousCharacterStart(text: String, offset: Int): Int

/**
 * Lets the keyboard send GIFs and stickers into [content] (the composer), as URIs to [onImage]:
 * Android keyboards such as Gboard do; elsewhere [content] is shown as it is.
 */
@Composable
expect fun AcceptKeyboardImages(onImage: (String) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit)

/** Whether the system's fonts can draw [emoji] (newer emoji are left out where they can't). */
expect fun canShowEmoji(emoji: String): Boolean

/** The Unicode name of [codePoint] ("GRINNING FACE"), for searching emoji by name. */
expect fun unicodeName(codePoint: Int): String?

/** Country [code]'s name in English and in the user's language ("Germany Deutschland"). */
expect fun countryNames(code: String): String

/** Text drawn with the system's own emoji font (on Android: no EmojiCompat replacement). */
expect val systemEmojiStyle: PlatformTextStyle?

/** Whether one character as the user sees it ([cluster]) is an emoji, and nothing else. */
expect fun isEmojiCluster(cluster: String): Boolean

/**
 * Asks keyboards not to learn from what is typed in [content]'s text fields while [enabled]: no
 * personalised suggestions, nothing added to their dictionaries (Android's
 * IME_FLAG_NO_PERSONALIZED_LEARNING; keyboards may ignore it). Elsewhere [content] as it is.
 */
@Composable
expect fun IncognitoKeyboard(enabled: Boolean, content: @Composable () -> Unit)
