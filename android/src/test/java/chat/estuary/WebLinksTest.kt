package chat.estuary

import chat.estuary.ui.timeline.autolinkHtml
import chat.estuary.ui.timeline.findWebLinks
import org.junit.Assert.assertEquals
import org.junit.Test

class WebLinksTest {

    private fun links(text: String) = findWebLinks(text).map { it.raw to it.url }

    @Test
    fun findsBareDomains() {
        assertEquals(listOf("example.com" to "https://example.com"), links("see example.com."))
        assertEquals(
            listOf("estuary.devs.surf/privacy" to "https://estuary.devs.surf/privacy"),
            links("policy: estuary.devs.surf/privacy"),
        )
        assertEquals(listOf("iiit.ac.in" to "https://iiit.ac.in"), links("(iiit.ac.in)"))
        assertEquals(listOf("docs.rs/serde" to "https://docs.rs/serde"), links("docs.rs/serde"))
        assertEquals(listOf("localhost.dev:8080/a?b=1" to "https://localhost.dev:8080/a?b=1"), links("localhost.dev:8080/a?b=1"))
    }

    @Test
    fun keepsSchemesAndWww() {
        assertEquals(listOf("https://a.org/x" to "https://a.org/x"), links("go to https://a.org/x!"))
        assertEquals(listOf("www.example.org" to "https://www.example.org"), links("www.example.org"))
    }

    @Test
    fun leavesNonLinksAlone() {
        for (text in listOf(
            "e.g. this", "i.e. that", "pi is 3.14", "v1.2.3", "main.rs", "notes.md", "setup.py",
            "the end.Today we", "Mr.Smith", "alice@example.com", "@alice:example.org", "a/b.com",
            "file.txt", "#room:example.org",
        )) {
            assertEquals(text, emptyList<Pair<String, String>>(), links(text))
        }
    }

    @Test
    fun linksBareDomainsInHtml() {
        assertEquals(
            """hi <a href="https://example.com">example.com</a> <b>x</b>""",
            autolinkHtml("hi example.com <b>x</b>", written = false),
        )
    }
}
