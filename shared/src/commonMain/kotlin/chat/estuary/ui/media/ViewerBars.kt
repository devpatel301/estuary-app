package chat.estuary.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Whether the photo and video viewer's bars show. A tap or click on the picture hides them and
 * brings them back. With a [mouse], moving it brings them back too, and they go once it has been
 * still for a moment, unless it's on one of them.
 */
@Stable
internal class ViewerBars(val mouse: Boolean) {
    var shown by mutableStateOf(true)
        private set

    /** Goes up with every sign of the user: the wait before the bars go starts over. */
    var activity by mutableIntStateOf(0)
        private set

    private var mouseAt: Offset? = null
    private var hiddenAt: Offset? = null

    fun show() {
        shown = true
        activity++
    }

    fun hide() {
        shown = false
        hiddenAt = mouseAt
    }

    fun toggle() = if (shown) hide() else show()

    /** The mouse is at [position]; [slop]: how far it moves by accident, as when clicking. */
    fun onMouse(position: Offset, slop: Float) {
        // Compose reports a move to the same place whenever the layout changes, and the bars going
        // changes it: taken for the user's, they'd come right back.
        if (position == mouseAt) return
        mouseAt = position
        val from = hiddenAt
        if (!shown && from != null && (position - from).getDistance() < slop) return
        show()
    }
}

/** The viewer's bars; [onBar]: whether the mouse is on one of them. */
@Composable
internal fun rememberViewerBars(mouse: Boolean, onBar: () -> Boolean, idleMs: Long = BARS_IDLE_MS): ViewerBars {
    val bars = remember(mouse) { ViewerBars(mouse) }
    LaunchedEffect(bars, idleMs) {
        if (!mouse) return@LaunchedEffect
        // Not read in composition: the viewer would recompose with every move of the mouse.
        snapshotFlow { bars.activity to onBar() }.collectLatest { (_, isOnBar) ->
            if (isOnBar) return@collectLatest
            delay(idleMs)
            bars.hide()
        }
    }
    return bars
}

/** Tells [bars] where the mouse goes over the viewer, whatever is under it. */
internal fun Modifier.showsBars(bars: ViewerBars): Modifier = if (!bars.mouse) {
    this
} else {
    pointerInput(bars) {
        val slop = MOUSE_SLOP.toPx()
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Enter && event.type != PointerEventType.Move) continue
                event.changes.firstOrNull { it.type == PointerType.Mouse }?.let { bars.onMouse(it.position, slop) }
            }
        }
    }
}

private const val BARS_IDLE_MS = 2_500L
private val MOUSE_SLOP = 6.dp
