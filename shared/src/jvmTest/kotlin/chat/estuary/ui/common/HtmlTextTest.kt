package chat.estuary.ui.common

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlTextTest {
    @Test
    fun formattingLinksAndBreaks() {
        val text = simpleHtmlToAnnotatedString("Hi <b>there</b>,<br/>see <a href=\"https://example.org\">this</a> &amp; that")
        assertEquals("Hi there,\nsee this & that", text.text)
        val bold = text.spanStyles.single { it.item.fontWeight == FontWeight.Bold }
        assertEquals("there", text.text.substring(bold.start, bold.end))
        val link = text.getLinkAnnotations(0, text.length).single()
        assertEquals("https://example.org", (link.item as LinkAnnotation.Url).url)
        assertEquals("this", text.text.substring(link.start, link.end))
    }

    @Test
    fun blocksListsAndAnnotations() {
        val text = simpleHtmlToAnnotatedString("<p>One</p><p>Two  words</p><ul><li>a</li><li>b</li></ul><annotation pill=\"3\">Alice</annotation>")
        assertEquals("One\nTwo words\n• a\n• b\nAlice", text.text)
        val pill = text.getStringAnnotations("pill", 0, text.length).single()
        assertEquals("3", pill.item)
        assertEquals("Alice", text.text.substring(pill.start, pill.end))
    }
}
