package chat.estuary.ui.common

import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput

/**
 * A right-click (a mouse's secondary button) runs [action]: on the desktop, what a long press
 * does on a touch screen (a message's actions, a chat's options). `null`: nothing. Touch screens
 * never press a secondary button, so it changes nothing there.
 */
fun Modifier.onSecondaryClick(action: (() -> Unit)?): Modifier {
    if (action == null) return this
    return composed {
        val current by rememberUpdatedState(action)
        pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    // Before what's inside sees it: the outermost element (the message, the row)
                    // answers for all of it.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed &&
                        event.changes.none { it.isConsumed }
                    ) {
                        event.changes.forEach { it.consume() }
                        current()
                    }
                }
            }
        }
    }
}
