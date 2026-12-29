package chat.estuary.ui.media

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Zooming a photo with a trackpad or a wheel, drawn off screen: a black picture with a red square in
 * the middle, whose width on screen says how far it's zoomed.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ScrollZoomTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var pager: PagerState
    private lateinit var scene: ImageComposeScene
    private var time = 0L

    @Before
    fun open() {
        val picture = File(folder.root, "picture.png")
        val image = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB)
        for (x in MIDDLE - SQUARE / 2 until MIDDLE + SQUARE / 2) {
            for (y in MIDDLE - SQUARE / 2 until MIDDLE + SQUARE / 2) image.setRGB(x, y, 0xFF0000)
        }
        ImageIO.write(image, "png", picture)
        scene = ImageComposeScene(width = SIZE, height = SIZE) {
            pager = rememberPagerState { 3 }
            HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                ZoomableImage(picture.path, active = page == pager.settledPage, inPager = true)
            }
        }
        val until = System.nanoTime() + 5_000_000_000
        while (square().isEmpty() && System.nanoTime() < until) Thread.sleep(10)
        assertEquals(SQUARE, square().width)
    }

    @After
    fun close() = scene.close()

    /** Where the red is, across the middle of the picture. */
    private fun square(): IntRange {
        time += 16_000_000L
        val bitmap = Bitmap.makeFromImage(scene.render(time))
        val red = (0 until SIZE).filter { Color.getR(bitmap.getColor(it, MIDDLE)) > 128 }
        return if (red.isEmpty()) IntRange.EMPTY else red.first()..red.last()
    }

    private val IntRange.width get() = last - first + 1

    /** Draws until what is animated has ended. */
    private fun settled(): IntRange {
        repeat(60) { square() }
        return square()
    }

    private fun scroll(x: Float = 0f, y: Float = 0f, ctrl: Boolean = false, at: Float = MIDDLE.toFloat()) {
        scene.sendPointerEvent(
            PointerEventType.Scroll,
            Offset(at, MIDDLE.toFloat()),
            scrollDelta = Offset(x, y),
            keyboardModifiers = PointerKeyboardModifiers(isCtrlPressed = ctrl),
        )
        square()
    }

    @Test
    fun aPinchZoomsInAndOut() {
        repeat(10) { scroll(y = -0.05f, ctrl = true) }
        val zoomed = square().width
        assertTrue("$zoomed", zoomed > SQUARE * 1.5)
        repeat(5) { scroll(y = 0.05f, ctrl = true) }
        assertTrue(square().width < zoomed)
        // Not smaller than the whole picture.
        repeat(20) { scroll(y = 0.05f, ctrl = true) }
        assertEquals(SQUARE, square().width)
    }

    @Test
    fun itStopsAtTheLargestZoom() {
        repeat(30) { scroll(y = -1f, ctrl = true) }
        assertEquals(SQUARE * 6f, settled().width.toFloat(), 2f)
    }

    @Test
    fun quickStepsOfAWheelAddUp() {
        repeat(3) { scroll(y = -1f, ctrl = true) }
        assertEquals(SQUARE * 1.25f * 1.25f * 1.25f, settled().width.toFloat(), 2f)
    }

    @Test
    fun whatIsUnderThePointerStaysThere() {
        val edge = square().last
        repeat(10) { scroll(y = -0.05f, ctrl = true, at = edge.toFloat()) }
        assertEquals(edge.toFloat(), square().last.toFloat(), 2f)
        assertTrue(square().width > SQUARE * 1.5)
    }

    @Test
    fun scrollingMovesAZoomedPictureAndElseTurnsThePage() {
        repeat(4) { scroll(y = -1f, ctrl = true) }
        val before = settled()
        repeat(3) { scroll(x = 0.5f) }
        val after = settled()
        assertEquals(before.width.toFloat(), after.width.toFloat(), 2f)
        assertTrue("${before.first} ${after.first}", after.first < before.first)
        // As far as its edge, and the page stays.
        repeat(30) { scroll(x = 1f) }
        val _ = settled()
        assertEquals(0, pager.currentPage)
        // The whole picture again: the pager's turn.
        repeat(20) { scroll(y = 1f, ctrl = true) }
        assertEquals(SQUARE, settled().width)
        repeat(30) { scroll(x = 1f) }
        val _ = settled()
        assertTrue(pager.currentPage > 0)
    }

    private companion object {
        const val SIZE = 400
        const val MIDDLE = SIZE / 2
        const val SQUARE = 40
    }
}
