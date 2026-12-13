package chat.estuary.ui.emoji

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiDataTest {
    @Test
    fun theBundledListsLoad() = runBlocking {
        val categories = EmojiData.load()
        assertEquals(9, categories.size)
        val all = categories.flatMap { it.emojis }
        assertTrue("${all.size} emoji", all.size > 1_500)
        // 👍 has skin tones, found through any of its versions.
        val thumbs = EmojiData.byVersion.getValue("👍🏽")
        assertEquals("👍", thumbs.emoji)
    }
}
