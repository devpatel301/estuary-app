package chat.estuary.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import chat.estuary.prefs.ReplySwipe
import chat.estuary.resources.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs

/**
 * Swiping what this is on to reply to it: [offset] follows the finger [towards] its side (whoever
 * lays the message out moves it by that), and letting go past [distance] pixels does [onReply].
 * [key]: which message, so one that takes another's place starts afresh.
 */
@Composable
fun Modifier.swipeToReply(
    key: Any?,
    offset: Animatable<Float, AnimationVector1D>,
    towards: ReplySwipe,
    distance: Float,
    vibrate: Boolean,
    onReply: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reply by rememberUpdatedState(onReply)
    // The way it goes: 1 to the right, -1 to the left.
    val way = if (towards == ReplySwipe.Right) 1f else -1f
    return pointerInput(key, way, distance, vibrate) {
        var armed = false
        detectHorizontalDragGestures(
            onDragStart = { armed = false },
            onDragEnd = {
                if (offset.value * way >= distance) reply()
                scope.launch { offset.animateTo(0f) }
            },
            onDragCancel = { scope.launch { offset.animateTo(0f) } },
        ) { change, amount ->
            change.consume()
            val far = ((offset.value + amount) * way).coerceIn(0f, distance * 1.3f)
            // A tick where letting go starts to reply.
            if (!armed && far >= distance) {
                armed = true
                if (vibrate) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            scope.launch { offset.snapTo(far * way) }
        }
    }
}

/**
 * [swipeToReply] with two fingers on a trackpad, over what this is on. The system doesn't say when
 * the fingers are lifted, so this replies as soon as the swipe has gone [distance], once, and the
 * next swipe starts after a pause.
 */
@Composable
fun Modifier.trackpadSwipeToReply(
    key: Any?,
    offset: Animatable<Float, AnimationVector1D>,
    towards: ReplySwipe,
    distance: Float,
    onReply: () -> Unit,
): Modifier {
    val scope = rememberCoroutineScope()
    val reply by rememberUpdatedState(onReply)
    val way = if (towards == ReplySwipe.Right) 1f else -1f
    return pointerInput(key, way, distance) {
        awaitPointerEventScope {
            while (true) {
                var event: PointerEvent? = awaitScroll()
                // Which way it starts is the way it goes: scrolling the chat never replies.
                val sideways = event!!.let { abs(it.sidewaysScroll()) > abs(it.changes.first().scrollDelta.y) }
                var far = 0f
                var replied = false
                while (event != null) {
                    if (sideways && !replied) {
                        // Scrolling right moves what is on screen to the left.
                        far = (far - event.sidewaysScroll() * SCROLL_STEP.toPx() * way).coerceIn(0f, distance)
                        val now = far * way
                        if (far >= distance) {
                            replied = true
                            reply()
                            scope.launch {
                                offset.snapTo(now)
                                offset.animateTo(0f)
                            }
                        } else {
                            scope.launch { offset.snapTo(now) }
                        }
                    }
                    if (sideways) event.changes.forEach { it.consume() }
                    event = withTimeoutOrNull(SWIPE_PAUSE_MS) { awaitScroll() }
                }
                if (sideways && !replied) scope.launch { offset.animateTo(0f) }
            }
        }
    }
}

/** How far one step of scrolling moves, as in Compose's own scrolling on macOS. */
private val SCROLL_STEP = 10.dp

private const val SWIPE_PAUSE_MS = 200L

/** The next scroll that nothing inside (a wide code block) has used. */
private suspend fun AwaitPointerEventScope.awaitScroll(): PointerEvent {
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.any { it.isConsumed }) continue
        if (event.sidewaysScroll() != 0f || event.changes.any { it.scrollDelta.y != 0f }) return event
    }
}

private val onLinux = System.getProperty("os.name").orEmpty().startsWith("Linux")

/** How far [this] scrolls to the right (left: less than 0). */
private fun PointerEvent.sidewaysScroll(): Float = when {
    type == PointerEventType.Scroll -> changes.first().scrollDelta.x
    // X11 has buttons for scrolling sideways, which Java passes on as the 4th and 5th (a mouse's
    // own side buttons come after them).
    onLinux && type == PointerEventType.Press && buttons.isBackPressed -> -1f
    onLinux && type == PointerEventType.Press && buttons.isForwardPressed -> 1f
    else -> 0f
}

/** The arrow a message swiped to reply uncovers, growing until letting go replies. */
@Composable
fun BoxScope.SwipeToReplyArrow(offset: Animatable<Float, AnimationVector1D>, towards: ReplySwipe, distance: Float) {
    Icon(
        painterResource(Res.drawable.ic_reply),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .align(if (towards == ReplySwipe.Right) Alignment.CenterStart else Alignment.CenterEnd)
            .size(24.dp)
            .graphicsLayer {
                val progress = (abs(offset.value) / distance).coerceIn(0f, 1f)
                alpha = progress
                scaleX = 0.6f + 0.4f * progress
                scaleY = scaleX
            },
    )
}
