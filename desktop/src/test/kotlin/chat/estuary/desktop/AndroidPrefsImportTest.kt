package chat.estuary.desktop

import chat.estuary.prefs.PropertiesFileStore
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class AndroidPrefsImportTest {
    @Test
    fun androidSettingsBecomeTheDesktops() {
        val dir = Files.createTempDirectory("prefs").toFile()
        val xml = dir.resolve("app_prefs.xml")
        xml.writeText(
            """<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <boolean name="enter_sends" value="true" />
                <int name="app_lock_delay" value="300" />
                <string name="start_tab">Spaces</string>
                <string name="quote">a &amp; b</string>
                <long name="last" value="1765000000000" />
                <set name="pinned"><string>a</string><string>b</string></set>
            </map>""",
        )
        val out = dir.resolve("app_prefs.properties")
        DesktopBackup.importAndroidPrefs(xml, out)
        val store = PropertiesFileStore(out)
        assertEquals(true, store.getBoolean("enter_sends", false))
        assertEquals(300, store.getInt("app_lock_delay", 0))
        assertEquals("Spaces", store.getString("start_tab"))
        assertEquals("a & b", store.getString("quote"))
        assertEquals("1765000000000", store.getString("last"))
        assertEquals(setOf("a", "b"), store.getStringSet("pinned"))
    }
}
