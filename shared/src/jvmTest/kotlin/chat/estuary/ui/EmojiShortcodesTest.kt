package chat.estuary.ui

import chat.estuary.ui.timeline.EmojiShortcodes
import chat.estuary.ui.timeline.shortcodeQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiShortcodesTest {
    private val table = EmojiShortcodes.parse(
        "# comment\n😂\tjoy\n😀\tgrinning\n👍\t+1 thumbsup\n😹\tjoy_cat\n",
    )

    @Test
    fun prefixMatchesComeFirstShortestFirst() {
        val found = EmojiShortcodes.search(table, "jo", 10)
        assertEquals(listOf("joy", "joy_cat"), found.map { it.shortcode })
        assertEquals("😂", found.first().emoji)
    }

    @Test
    fun anAliasNamesTheEmoji() {
        assertEquals("+1", EmojiShortcodes.search(table, "+1", 10).single().shortcode)
        assertEquals("thumbsup", EmojiShortcodes.search(table, "thumb", 10).single().shortcode)
        // Contains, after the prefix matches.
        assertTrue(EmojiShortcodes.search(table, "cat", 10).any { it.shortcode == "joy_cat" })
    }

    @Test
    fun onlyAColonStartingAWordAsks() {
        assertEquals("jo", shortcodeQuery("hello :jo"))
        assertNull(shortcodeQuery("at 10:30"))
        assertNull(shortcodeQuery("note: hi"))
        assertNull(shortcodeQuery(":j"))
    }
}
