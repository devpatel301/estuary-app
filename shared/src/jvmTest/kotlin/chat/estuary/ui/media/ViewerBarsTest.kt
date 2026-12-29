package chat.estuary.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The photo viewer's bars with a mouse: a picture with a bar on top, drawn off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class ViewerBarsTest {

    private lateinit var bars: ViewerBars
    private var progress by mutableIntStateOf(1)

    private val scene = ImageComposeScene(width = 400, height = 400) {
        val top = remember { MutableInteractionSource() }
        val onTop by top.collectIsHoveredAsState()
        bars = rememberViewerBars(mouse = true, onBar = { onTop }, idleMs = IDLE_MS)
        Box(Modifier.fillMaxSize().showsBars(bars)) {
            Box(Modifier.fillMaxSize().clickable(onClick = bars::toggle))
            AnimatedVisibility(bars.shown, Modifier.align(Alignment.TopCenter).hoverable(top), fadeIn(), fadeOut()) {
                Box(Modifier.fillMaxWidth().height(50.dp))
            }
            // A video's progress, say: the layout changes while the mouse is still.
            Box(Modifier.align(Alignment.BottomStart).size(progress.dp, 4.dp))
        }
    }

    @After
    fun close() = scene.close()

    /** Draws for [ms], the way a window does. */
    private fun pass(ms: Long) {
        val until = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < until) {
            scene.render(System.nanoTime())
            Thread.sleep(8)
        }
    }

    private fun move(x: Float, y: Float) {
        scene.sendPointerEvent(PointerEventType.Move, Offset(x, y))
        pass(30)
    }

    @Test
    fun theyGoOnceTheMouseIsStillAndStayAway() {
        move(200f, 200f)
        assertTrue(bars.shown)
        // Long enough to fade out, which changes the layout, and to come back if that counted.
        pass(IDLE_MS + 100)
        repeat(20) {
            assertFalse(bars.shown)
            pass(50)
        }
        move(230f, 200f)
        assertTrue(bars.shown)
    }

    @Test
    fun theyGoWhileSomethingElseChangesTheLayout() {
        move(200f, 200f)
        repeat(20) {
            progress++
            pass(IDLE_MS / 10)
        }
        assertFalse(bars.shown)
    }

    @Test
    fun theyStayWhileTheMouseIsOnOne() {
        move(200f, 200f)
        move(200f, 20f)
        pass(IDLE_MS * 3)
        assertTrue(bars.shown)
        move(200f, 200f)
        pass(IDLE_MS + 100)
        assertFalse(bars.shown)
    }

    @Test
    fun aClickOnThePictureHidesThemAndBringsThemBack() {
        move(200f, 200f)
        click()
        assertFalse(bars.shown)
        // The hand shakes a little.
        move(202f, 201f)
        assertFalse(bars.shown)
        click()
        assertTrue(bars.shown)
    }

    private fun click() {
        scene.sendPointerEvent(PointerEventType.Press, Offset(200f, 200f))
        scene.sendPointerEvent(PointerEventType.Release, Offset(200f, 200f))
        pass(30)
    }

    private companion object {
        const val IDLE_MS = 300L
    }
}
