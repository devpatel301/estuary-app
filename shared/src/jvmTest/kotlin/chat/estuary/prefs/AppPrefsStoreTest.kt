package chat.estuary.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class AppPrefsStoreTest {

    @Test
    fun preferencesSurviveARestart() {
        val dir = Files.createTempDirectory("estuary-prefs-test").toFile()
        try {
            val file = dir.resolve("prefs.properties")
            val first = AppPrefsStore(PropertiesFileStore(file))
            first.update {
                it.copy(
                    enterSends = !it.enterSends,
                    appLockDelaySeconds = 90,
                    wallpaperDim = 0.25f,
                    wallpaper = "#123456",
                    startTab = StartTab.Spaces,
                    spaceGrouping = mapOf("account\tspace" to true, "other" to false),
                    accountLooks = mapOf("a1" to AccountLook(label = "Work\ttab", color = 3), "a2" to AccountLook(color = 1)),
                    whatsAppCallOptions = setOf(WhatsAppCallOption.Voice, WhatsAppCallOption.Phone),
                )
            }
            val saved = first.current

            val reopened = AppPrefsStore(PropertiesFileStore(file)).current
            // A tab in a label is written as a space (the stored form separates fields with tabs).
            assertEquals(saved.copy(accountLooks = mapOf("a1" to AccountLook(label = "Work tab", color = 3), "a2" to AccountLook(color = 1))), reopened)

            first.update { it.copy(wallpaper = null) }
            assertNull(AppPrefsStore(PropertiesFileStore(file)).current.wallpaper)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parsesHexColoursLikeAndroid() {
        assertEquals(0xFFFF0000.toInt(), parseArgbColor("#FF0000"))
        assertEquals(0x80123456.toInt(), parseArgbColor("#80123456"))
        assertEquals(0x123456 or (0xFF shl 24), AppPrefs(wallpaper = "#123456").wallpaperColor)
        assertNull(AppPrefs(wallpaper = "#12345").wallpaperColor)
    }
}
