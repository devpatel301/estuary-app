package chat.estuary.platform

import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import androidx.core.view.inputmethod.EditorInfoCompat

/** What compose-rich-editor draws in an empty last line (so also in an empty field) to give it a height. */
private const val ANCHOR = "\u200B"

/**
 * Tells the keyboard the [typed] text rather than what the rich-text editor's field draws for it:
 * - [ANCHOR] at the end: with the cursor after it, a second letter typed quickly went in beside the
 *   first instead of continuing the word ("HHe" for "He");
 * - a space for each new line: SwiftKey takes back a space before Enter, so a second Enter took the
 *   first one's line away.
 *
 * Positions are the same in both.
 */
internal class TypedTextConnection(
    private val field: InputConnection,
    private val typed: () -> String,
) : InputConnectionWrapper(field, false) {

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? =
        field.getExtractedText(request, flags)?.apply {
            val drawn = (text ?: return@apply).removeSuffix(ANCHOR)
            text = typed().takeIf { it.length == drawn.length } ?: drawn
            selectionStart = selectionStart.coerceAtMost(drawn.length)
            selectionEnd = selectionEnd.coerceAtMost(drawn.length)
        }

    private fun <T> read(part: (text: CharSequence, start: Int, end: Int) -> T): T? =
        getExtractedText(ExtractedTextRequest(), 0)?.let {
            part(it.text ?: return null, minOf(it.selectionStart, it.selectionEnd), maxOf(it.selectionStart, it.selectionEnd))
        }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? =
        read { text, start, _ -> text.subSequence((start - n).coerceIn(0, start), start) }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? =
        read { text, _, end -> text.subSequence(end, end + n.coerceIn(0, text.length - end)) }

    override fun getSelectedText(flags: Int): CharSequence? =
        read { text, start, end -> text.subSequence(start, end).takeIf { it.isNotEmpty() } }

    override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): SurroundingText? =
        read { text, start, end ->
            val from = (start - beforeLength).coerceIn(0, start)
            SurroundingText(text.subSequence(from, end + afterLength.coerceIn(0, text.length - end)), start - from, end - from, from)
        }

    override fun getCursorCapsMode(reqModes: Int): Int =
        read { text, start, _ -> TextUtils.getCapsMode(text, start, reqModes) } ?: 0
}

/** [field] telling the keyboard the [typed] text, also in what it's told at the start. */
internal fun EditorInfo.typedTextConnection(field: InputConnection, typed: () -> String): InputConnection {
    val connection = TypedTextConnection(field, typed)
    connection.getExtractedText(ExtractedTextRequest(), 0)?.let {
        initialSelStart = it.selectionStart
        initialSelEnd = it.selectionEnd
        EditorInfoCompat.setInitialSurroundingText(this, it.text ?: "")
    }
    return connection
}
