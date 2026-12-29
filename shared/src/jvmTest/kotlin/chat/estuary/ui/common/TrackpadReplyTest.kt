package chat.estuary.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import chat.estuary.prefs.ReplySwipe
import org.junit.Assert.assertEquals
import org.junit.Test

/** Two fingers on a trackpad over a message: one reply for one swipe, and none for scrolling. */
@OptIn(ExperimentalComposeUiApi::class)
class TrackpadReplyTest {
    private fun replies(towards: ReplySwipe, vararg swipes: List<Offset>): Int {
        var replies = 0
        val scene = ImageComposeScene(width = 400, height = 100) {
            val offset = remember { Animatable(0f) }
            Box(Modifier.fillMaxSize().trackpadSwipeToReply("message", offset, towards, distance = 44f) { replies++ })
        }
        try {
            var time = 0L
            fun frame() {
                val _ = scene.render(time)
                time += 16_000_000L
            }
            frame()
            swipes.forEach { swipe ->
                swipe.forEach {
                    scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 50f), scrollDelta = it)
                    frame()
                }
                Thread.sleep(400) // Longer than the pause that ends a swipe.
                frame()
            }
        } finally {
            scene.close()
        }
        return replies
    }

    private val left = List(5) { Offset(1f, 0f) }
    private val right = List(5) { Offset(-1f, 0f) }

    @Test
    fun aSwipeRepliesOnce() {
        assertEquals(1, replies(ReplySwipe.Left, left))
        // The trackpad goes on sending after the fingers have left it.
        assertEquals(1, replies(ReplySwipe.Left, left + left + left))
        assertEquals(2, replies(ReplySwipe.Left, left, left))
    }

    @Test
    fun theSettingSaysWhichWay() {
        assertEquals(0, replies(ReplySwipe.Left, right))
        assertEquals(1, replies(ReplySwipe.Right, right))
        assertEquals(0, replies(ReplySwipe.Right, left))
    }

    @Test
    fun shortSwipesAndScrollingDoNothing() {
        assertEquals(0, replies(ReplySwipe.Left, left.take(3), left.take(3)))
        // Down the chat, with fingers drifting sideways.
        assertEquals(0, replies(ReplySwipe.Left, listOf(Offset(0f, 2f)) + left))
    }
}
