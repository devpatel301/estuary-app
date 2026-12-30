package chat.estuary

import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import chat.estuary.platform.AcceptKeyboardImages
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.BasicRichTextEditor
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The rich-text editor draws an invisible character in an empty line and a space for a new line.
 * Seeing those, SwiftKey typed the first capital twice, and took a new line away at the next Enter.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(AndroidJUnit4::class)
class ComposerKeyboardTest {
    @get:Rule
    val compose = createComposeRule()

    /** What the keyboard reads: the text, with "|" at the cursor. */
    private fun InputConnection.seen(): String {
        val all = getExtractedText(ExtractedTextRequest(), 0)
        val shown = all.text.substring(0, all.selectionStart) + "|" + all.text.substring(all.selectionStart)
        assertEquals(shown, "${getTextBeforeCursor(50, 0)}|${getTextAfterCursor(50, 0)}")
        val around = requireNotNull(getSurroundingText(50, 50, 0))
        assertEquals(shown, StringBuilder(around.text).insert(around.selectionStart, "|").toString())
        return shown
    }

    @Test
    fun keyboardIsToldTheTextAsTyped() {
        val editor = RichTextState()
        val request = AtomicReference<PlatformTextInputMethodRequest>()
        val capture = PlatformTextInputInterceptor { input, _ ->
            request.set(input)
            awaitCancellation()
        }
        compose.setContent {
            InterceptPlatformTextInput(capture) {
                AcceptKeyboardImages(onImage = {}, text = { editor.toText() }) {
                    BasicRichTextEditor(
                        state = editor,
                        modifier = Modifier.testTag("composer"),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    )
                }
            }
        }
        // A tap in the empty field leaves the cursor after the invisible character.
        compose.onNodeWithTag("composer").performTouchInput { click(centerRight) }
        compose.waitUntil(10_000) { request.get() != null }

        compose.runOnIdle {
            val info = EditorInfo()
            val keyboard = request.get().createInputConnection(info)
            assertEquals(0, info.initialSelStart)
            assertEquals(0, info.initialSelEnd)
            assertEquals("", EditorInfoCompat.getInitialTextBeforeCursor(info, 50, 0).toString())
            assertEquals("|", keyboard.seen())
            // A capital, as in a field that is really empty.
            val sentences = TextUtils.CAP_MODE_SENTENCES
            assertEquals(TextUtils.getCapsMode("", 0, sentences), keyboard.getCursorCapsMode(sentences))

            keyboard.setComposingText("H", 1)
            assertEquals("H|", keyboard.seen())
            assertEquals(0, keyboard.getCursorCapsMode(sentences))
            keyboard.setComposingText("He", 1)
            assertEquals("He|", keyboard.seen())
            assertEquals("e|", "${keyboard.getTextBeforeCursor(1, 0)}|${keyboard.getTextAfterCursor(1, 0)}")

            // A new line is one, with nothing after it; a second one stays.
            keyboard.commitText("He\n", 1)
            assertEquals("He\n|", keyboard.seen())
            assertEquals("\n|", "${keyboard.getTextBeforeCursor(1, 0)}|${keyboard.getTextAfterCursor(1, 0)}")
            keyboard.commitText("\n", 1)
            assertEquals("He\n\n|", keyboard.seen())
            keyboard.commitText("y", 1)
            assertEquals("He\n\ny", editor.toText())
        }
    }
}
