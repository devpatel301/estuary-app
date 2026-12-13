package chat.estuary.ui.common

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * What the app's keyboard shortcuts do (the desktop; Esc is back, through the same path as
 * Android's back gesture). The window maps keys to these ([shortcutFor]) and hands them to
 * [chat.estuary.app.AppRequests.onShortcut]; the screens they're about act on them.
 */
enum class Shortcut {
    /** Ctrl+K: the Search tab, to find a chat or a message anywhere. */
    SearchChats,

    /** Ctrl+F: search the open chat (with none open, like [SearchChats]). */
    SearchInChat,

    /** Alt+↓, Ctrl+Tab, Ctrl+Page Down: the chat below the open one in the list. */
    NextChat,

    /** Alt+↑, Ctrl+Shift+Tab, Ctrl+Page Up: the chat above it. */
    PreviousChat,

    /** Ctrl+N: start a chat. */
    NewChat,

    /** Ctrl+, (comma): Settings. */
    Settings,
}

/** The shortcut a key press is, if any (Ctrl or, on a Mac, ⌘). */
fun shortcutFor(event: KeyEvent): Shortcut? {
    if (event.type != KeyEventType.KeyDown) return null
    val command = event.isCtrlPressed || event.isMetaPressed
    return when {
        command && event.key == Key.K -> Shortcut.SearchChats
        command && event.key == Key.F -> Shortcut.SearchInChat
        command && event.key == Key.N -> Shortcut.NewChat
        command && event.key == Key.Comma -> Shortcut.Settings
        command && event.key == Key.Tab -> if (event.isShiftPressed) Shortcut.PreviousChat else Shortcut.NextChat
        command && event.key == Key.PageDown -> Shortcut.NextChat
        command && event.key == Key.PageUp -> Shortcut.PreviousChat
        event.isAltPressed && event.key == Key.DirectionDown -> Shortcut.NextChat
        event.isAltPressed && event.key == Key.DirectionUp -> Shortcut.PreviousChat
        else -> null
    }
}

/** The chat [step] places from [current] in [chats] (the first or last when none is open). */
fun <T> neighbour(chats: List<T>, current: (T) -> Boolean, step: Int): T? {
    if (chats.isEmpty()) return null
    val index = chats.indexOfFirst(current)
    if (index < 0) return if (step > 0) chats.first() else chats.last()
    return chats.getOrNull(index + step)
}
