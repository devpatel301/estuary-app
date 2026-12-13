package chat.estuary

import chat.estuary.ui.timeline.CustomEmoji
import chat.estuary.ui.timeline.autolinkHtml
import chat.estuary.ui.timeline.isLookupWorthy
import chat.estuary.ui.timeline.markEmoji
import chat.estuary.ui.timeline.roomQuery
import chat.estuary.ui.timeline.shortcodeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RichReferencesTest {

    @Test
    fun marksCustomEmoji() {
        val html = "hi <img data-mx-emoticon=\"\" height=\"32\" src=\"mxc://x.org/a\" alt=\":wave:\"> " +
            "<img src=\"mxc://x.org/b\" alt=\"photo\"> <img data-mx-emoticon width=\"64\" height=\"32\" " +
            "src=\"mxc://x.org/c\" alt=\"wide &amp; tall\">"
        val (marked, emoji) = markEmoji(html)
        assertEquals(
            listOf(CustomEmoji("mxc://x.org/a", ":wave:"), CustomEmoji("mxc://x.org/c", "wide & tall", 2f)),
            emoji,
        )
        assertTrue(marked, marked.contains("<annotation estuaryemoji=\"0\">�</annotation>"))
        assertTrue(marked, marked.contains("<annotation estuaryemoji=\"1\">�</annotation>"))
        // Other pictures are left alone (shown as their text).
        assertTrue(marked, marked.contains("<img src=\"mxc://x.org/b\" alt=\"photo\">"))
    }

    @Test
    fun linksMatrixIdsWrittenOut() {
        val html = "ask @alice:example.org in #rust:matrix.org at @10:30, " +
            "<a href=\"https://x.org\">@bob:x.org</a> <tt>@carol:x.org</tt>"
        val linked = autolinkHtml(html, written = true)
        assertTrue(
            linked,
            linked.contains("<a href=\"https://matrix.to/#/@alice:example.org\" data-estuary-written=\"1\">@alice:example.org</a>"),
        )
        assertTrue(
            linked,
            linked.contains("<a href=\"https://matrix.to/#/%23rust:matrix.org\" data-estuary-written=\"1\">#rust:matrix.org</a>"),
        )
        // Not a server name; inside links and code nothing changes.
        assertTrue(linked, linked.contains("at @10:30,"))
        assertTrue(linked, linked.contains("<a href=\"https://x.org\">@bob:x.org</a>"))
        assertTrue(linked, linked.contains("<tt>@carol:x.org</tt>"))
        // Without [written], only web links.
        assertEquals(html, autolinkHtml(html, written = false))
    }

    @Test
    fun looksUpOnlyRealServers() {
        assertTrue(isLookupWorthy("@alice:example.org"))
        assertTrue(isLookupWorthy("#room:localhost:8448"))
        assertFalse(isLookupWorthy("@10:30"))
    }

    @Test
    fun findsRoomQueries() {
        assertEquals("ru", roomQuery("join #ru"))
        assertEquals("", roomQuery("#"))
        assertEquals("rust la", roomQuery("see #rust la"))
        assertNull(roomQuery("# Heading"))
        assertNull(roomQuery("a#b"))
        assertNull(roomQuery("#rust:matrix.org"))
        assertNull(roomQuery("#a\nb"))
        assertNull(roomQuery("#room @al"))
    }

    @Test
    fun findsShortcodeQueries() {
        assertEquals("wa", shortcodeQuery("hi :wa"))
        assertEquals("blob_cat", shortcodeQuery(":blob_cat"))
        assertNull(shortcodeQuery("hi :w"))
        assertNull(shortcodeQuery("at 10:30"))
        assertNull(shortcodeQuery("#rust:ma"))
        assertNull(shortcodeQuery("https://x"))
        assertNull(shortcodeQuery("hi :)"))
    }
}
