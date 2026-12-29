package chat.estuary.ui.timeline

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.mohamedrejeb.richeditor.ui.BasicRichTextEditor
import org.junit.Assert.assertEquals
import org.junit.Test

/** Lists in the message box: laid out, and then left alone. Rendered off screen. */
@OptIn(ExperimentalComposeUiApi::class)
class ComposerListTest {

    /** How often the text is still laid out once it should have settled, at each interface size. */
    private fun layoutsAfterSettling(html: String): Map<Float, Int> = (20..60).associate { step ->
        val density = step / 20f
        val editor = composerState().apply { loadHtml(html) }
        var layouts = 0
        val scene = ImageComposeScene(width = 900, height = 700, density = Density(density)) {
            BasicRichTextEditor(
                state = editor,
                textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.5.sp),
                maxLines = 6,
                onTextLayout = { layouts++ },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        try {
            var time = 0L
            fun frames(count: Int) = repeat(count) {
                scene.render(time)
                time += 16_000_000L
            }
            frames(10)
            layouts = 0
            frames(20)
            density to layouts
        } finally {
            scene.close()
        }
    }.filterValues { it > 0 }

    private fun list(tag: String, lines: Int) = "<$tag>" + (1..lines).joinToString("") { "<li>Line $it</li>" } + "</$tag>"

    /** Up to 0.11.1 the width of "1. " never settled at 25 of these sizes: two layouts a frame. */
    @Test
    fun aNumberedListSettles() = assertEquals(emptyMap<Float, Int>(), layoutsAfterSettling(list("ol", 17)))

    @Test
    fun aBulletedListSettles() = assertEquals(emptyMap<Float, Int>(), layoutsAfterSettling(list("ul", 5)))

    @Test
    fun aListInAListSettles() =
        assertEquals(emptyMap<Float, Int>(), layoutsAfterSettling("<ol><li>One<ol><li>In it</li><li>Too</li></ol></li><li>Two</li></ol>"))
}
