package chat.estuary.ui.common

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(InternalComposeUiApi::class)
class ShortcutsTest {

    private fun shortcut(key: Key, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, meta: Boolean = false) =
        shortcutFor(
            KeyEvent(key, KeyEventType.KeyDown, isCtrlPressed = ctrl, isMetaPressed = meta, isAltPressed = alt, isShiftPressed = shift),
        )

    private val commands = mapOf(
        Key.K to Shortcut.SearchChats,
        Key.F to Shortcut.SearchInChat,
        Key.N to Shortcut.NewChat,
        Key.Comma to Shortcut.Settings,
        Key.One to Shortcut.ChatsTab,
        Key.Two to Shortcut.SpacesTab,
        Key.Three to Shortcut.SearchTab,
        Key.Slash to Shortcut.ShowShortcuts,
        Key.Equals to Shortcut.LargerInterface,
        Key.Minus to Shortcut.SmallerInterface,
        Key.Zero to Shortcut.NormalInterface,
    )

    @Test
    fun ctrlOrCommandRunsShortcuts() {
        for ((key, expected) in commands) {
            assertEquals("Ctrl+$key", expected, shortcut(key, ctrl = true))
            assertEquals("⌘+$key", expected, shortcut(key, meta = true))
        }
    }

    /** Windows reports AltGr as Ctrl+Alt: typing ń (Polish, AltGr+N) opened New chat too. */
    @Test
    fun altGrTypesAndRunsNothing() {
        for (key in commands.keys) {
            assertNull("AltGr+$key", shortcut(key, ctrl = true, alt = true))
            // Capitals, such as Ń.
            assertNull("AltGr+Shift+$key", shortcut(key, ctrl = true, alt = true, shift = true))
        }
    }

    @Test
    fun altAloneStillGoesThroughChats() {
        assertEquals(Shortcut.NextChat, shortcut(Key.DirectionDown, alt = true))
        assertEquals(Shortcut.PreviousChat, shortcut(Key.DirectionUp, alt = true))
        assertEquals(Shortcut.NextUnreadChat, shortcut(Key.DirectionDown, alt = true, shift = true))
        assertNull(shortcut(Key.N, alt = true))
    }
}
