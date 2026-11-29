package chat.estuary.ui.timeline

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import chat.estuary.R
import coil3.compose.AsyncImage
import java.io.File

// The chat screen's look and feel from the app's preferences: wallpaper, large emoji, the
// "Forwarded" label and the incognito keyboard.

/**
 * Asks keyboards not to learn from what is typed in [content]'s text fields while [enabled]: no
 * personalised suggestions, nothing added to their dictionaries
 * ([EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING]; keyboards may ignore it). Compose's text
 * fields don't expose IME flags, so the text input request is wrapped on its way to the system.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IncognitoKeyboard(enabled: Boolean, content: @Composable () -> Unit) {
    // A new interceptor restarts an open input session, so a change applies at once.
    val interceptor = remember(enabled) {
        object : PlatformTextInputInterceptor {
            override suspend fun interceptStartInputMethod(
                request: PlatformTextInputMethodRequest,
                nextHandler: PlatformTextInputSession,
            ): Nothing = if (!enabled) {
                nextHandler.startInputMethod(request)
            } else {
                nextHandler.startInputMethod(
                    object : PlatformTextInputMethodRequest {
                        override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                            val connection = request.createInputConnection(outAttributes)
                            outAttributes.imeOptions =
                                outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                            return connection
                        }
                    },
                )
            }
        }
    }
    InterceptPlatformTextInput(interceptor = interceptor, content = content)
}

/**
 * The chat background behind the messages: nothing for `null`, a colour for `#RRGGBB`, else a
 * picture file in the app's storage, cropped to fill and darkened by [dim] (0 to 1).
 */
@Composable
fun ChatWallpaper(wallpaper: String?, dim: Float, modifier: Modifier = Modifier) {
    if (wallpaper.isNullOrBlank()) return
    if (wallpaper.startsWith("#")) {
        val color = remember(wallpaper) {
            runCatching { Color(android.graphics.Color.parseColor(wallpaper)) }.getOrNull()
        } ?: return
        Box(modifier.fillMaxSize().background(color))
        return
    }
    Box(modifier.fillMaxSize()) {
        AsyncImage(
            model = remember(wallpaper) { File(wallpaper) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        val alpha = dim.coerceIn(0f, 1f)
        if (alpha > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = alpha)))
    }
}

/** "Forwarded" above a message forwarded from another chat, like WhatsApp. */
@Composable
fun ForwardedLabel(modifier: Modifier = Modifier) {
    val muted = LocalContentColor.current.copy(alpha = 0.7f)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.padding(bottom = 4.dp)) {
        Icon(painterResource(R.drawable.ic_forward), contentDescription = null, tint = muted, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            stringResource(R.string.chat_forwarded),
            style = MaterialTheme.typography.labelMedium,
            fontStyle = FontStyle.Italic,
            color = muted,
        )
    }
}

/**
 * With [enabled] ("Enter sends"), a hardware keyboard's Enter calls [onSend] and Shift+Enter
 * starts a new line in [state]. Soft keyboards show a Send key instead (`ImeAction.Send`).
 */
fun Modifier.sendOnEnter(enabled: Boolean, state: TextFieldState, onSend: () -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        onPreviewKeyEvent { event ->
            if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) {
                if (event.isShiftPressed) state.insertAtCursor("\n") else onSend()
            }
            true
        }
    }

/** The most emoji a message may have to show them large. */
private const val LARGE_EMOJI_MAX = 3

/**
 * How many emoji [text] is when it is nothing but 1 to 3 emoji (spaces between them are fine),
 * else 0. Emoji made of several code points (skin tones, families, flags, keycaps) count once.
 */
fun largeEmojiCount(text: String): Int {
    val trimmed = text.trim()
    // Three emoji of the longest kinds (ZWJ families, tag flags) stay well under this.
    if (trimmed.isEmpty() || trimmed.length > 48) return 0
    val clusters = BreakIterator.getCharacterInstance()
    clusters.setText(trimmed)
    var count = 0
    var start = clusters.first()
    var end = clusters.next()
    while (end != BreakIterator.DONE) {
        val cluster = trimmed.substring(start, end)
        if (cluster.isNotBlank()) {
            if (!isEmoji(cluster)) return 0
            count++
            if (count > LARGE_EMOJI_MAX) return 0
        }
        start = end
        end = clusters.next()
    }
    return count
}

/** Whether one grapheme cluster is an emoji (and nothing else). */
private fun isEmoji(cluster: String): Boolean {
    var pictographic = false
    var i = 0
    while (i < cluster.length) {
        val cp = cluster.codePointAt(i)
        when {
            UCharacter.hasBinaryProperty(cp, UProperty.EXTENDED_PICTOGRAPHIC) ||
                UCharacter.hasBinaryProperty(cp, UProperty.REGIONAL_INDICATOR) ||
                cp == KEYCAP -> pictographic = true
            // Skin tones, joiners, variation selectors, tags and keycap bases (digits, # and *)
            // only build emoji: on their own they aren't one.
            UCharacter.hasBinaryProperty(cp, UProperty.EMOJI_COMPONENT) || cp == VARIATION_TEXT -> Unit
            else -> return false
        }
        i += Character.charCount(cp)
    }
    return pictographic
}

private const val KEYCAP = 0x20E3
private const val VARIATION_TEXT = 0xFE0E

/** A message of [count] emoji ([largeEmojiCount]), shown large without a bubble. */
@Composable
fun LargeEmojiText(text: String, count: Int) {
    val base = MaterialTheme.typography.bodyLarge.fontSize.takeIf { it.isSpecified } ?: 16.sp
    val scale = when (count) {
        1 -> 3f
        2 -> 2.5f
        else -> 2.1f
    }
    Text(text.trim(), fontSize = base * scale, lineHeight = base * scale * 1.2f)
}
