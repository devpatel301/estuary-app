package chat.estuary.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import java.text.BreakIterator

// Java's character boundaries follow Unicode's grapheme clusters (emoji sequences included).
actual fun previousCharacterStart(text: String, offset: Int): Int {
    val characters = BreakIterator.getCharacterInstance().apply { setText(text) }
    return characters.preceding(offset).takeIf { it != BreakIterator.DONE } ?: (offset - 1)
}

@Composable
actual fun AcceptKeyboardImages(onImage: (String) -> Unit, text: () -> String, modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier) { content() }
}

// Skia falls back to the system's emoji font (Segoe UI Emoji, Apple Color Emoji, Noto Color Emoji).
actual fun canShowEmoji(emoji: String): Boolean = true

actual fun unicodeName(codePoint: Int): String? = runCatching { Character.getName(codePoint) }.getOrNull()

actual val systemEmojiStyle: androidx.compose.ui.text.PlatformTextStyle? = null

// "und-Zsye" (emoji presentation) is how fontconfig is asked for a font with colour emoji.
@OptIn(ExperimentalTextApi::class) // FontFamily by name
actual val systemEmojiFont: FontFamily? by lazy {
    if (!System.getProperty("os.name").orEmpty().startsWith("Linux")) return@lazy null
    FontMgr.default.matchFamilyStyleCharacter(null, FontStyle.NORMAL, arrayOf("und-Zsye"), 0x1F600)
        ?.use { FontFamily(it.familyName) }
}

// Emoji by code point range (Unicode 15's Extended_Pictographic blocks, near enough for "is this
// message only emoji"): the JVM's Character has these properties only from Java 21.
actual fun isEmojiCluster(cluster: String): Boolean {
    var pictographic = false
    var i = 0
    while (i < cluster.length) {
        val cp = cluster.codePointAt(i)
        when {
            isPictographic(cp) || cp in 0x1F1E6..0x1F1FF || cp == 0x20E3 -> pictographic = true
            // Skin tones, joiners, variation selectors, tags and keycap bases only build emoji.
            cp in 0x1F3FB..0x1F3FF || cp == 0x200D || cp == 0xFE0F || cp == 0xFE0E || cp in 0xE0020..0xE007F ||
                cp in '0'.code..'9'.code || cp == '#'.code || cp == '*'.code -> Unit
            else -> return false
        }
        i += Character.charCount(cp)
    }
    return pictographic
}

private fun isPictographic(cp: Int): Boolean =
    cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2300..0x23FF || cp in 0x2B00..0x2BFF ||
        cp in 0x2190..0x21FF || cp in 0x25A0..0x25FF || cp in 0x2900..0x297F || cp in 0x1FC00..0x1FFFD ||
        cp == 0x00A9 || cp == 0x00AE || cp == 0x203C || cp == 0x2049 || cp == 0x2122 || cp == 0x2139 ||
        cp == 0x24C2 || cp == 0x3030 || cp == 0x303D || cp == 0x3297 || cp == 0x3299

@Composable
actual fun IncognitoKeyboard(enabled: Boolean, content: @Composable () -> Unit) = content()
