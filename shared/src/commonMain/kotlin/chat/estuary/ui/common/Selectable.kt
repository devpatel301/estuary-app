package chat.estuary.ui.common

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import chat.estuary.app.LocalApp

/**
 * [content]'s text can be selected by dragging the mouse and copied, where there's a mouse and
 * keyboard (the desktop). On touch screens it's shown as it is: a long press there selects whole
 * messages, and screens copy their text with buttons.
 */
@Composable
fun SelectableWithMouse(content: @Composable () -> Unit) {
    if (LocalApp.current.platform.mouseAndKeyboard) SelectionContainer { content() } else content()
}
