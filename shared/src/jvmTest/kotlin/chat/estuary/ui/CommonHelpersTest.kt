package chat.estuary.ui

import chat.estuary.platform.encodeURLComponent
import chat.estuary.platform.icsEvent
import chat.estuary.platform.osmUrl
import chat.estuary.platform.vCard
import chat.estuary.ui.login.hostOf
import chat.estuary.ui.timeline.coordinates
import chat.estuary.ui.timeline.largeEmojiCount
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Helpers that replaced JVM or Android calls when the UI moved to common code. */
class CommonHelpersTest {

    @Test
    fun coordinatesLikeStringFormat() {
        for ((lat, lon) in listOf(52.370216 to 4.895168, -33.8688 to 151.20929, -0.000006 to 179.999995)) {
            assertEquals("%.5f, %.5f".format(Locale.ROOT, lat, lon), coordinates(lat, lon))
        }
        // Unlike String.format, no "-0.00000".
        assertEquals("0.00000, 0.00000", coordinates(0.0, -0.000004))
    }

    @Test
    fun hostOfServerUrls() {
        assertEquals("matrix.org", hostOf("https://matrix.org"))
        assertEquals("matrix.example.com", hostOf("https://matrix.example.com:8448/_matrix/"))
        assertNull(hostOf("matrix.org"))
    }

    @Test
    fun osmLinks() {
        assertEquals("https://www.openstreetmap.org/?mlat=1.5&mlon=2.5#map=16/1.5/2.5", osmUrl(1.5, 2.5, null))
        assertEquals("https://www.openstreetmap.org/search?query=Caf%C3%A9%20de%20Flore", osmUrl(null, null, "Café de Flore"))
        assertEquals("a-b_c.d~e%2F%3F%26", "a-b_c.d~e/?&".encodeURLComponent())
    }

    @Test
    fun calendarAndContactFilesEscapeText() {
        val ics = icsEvent("Dinner, then; drinks", 1_765_000_000_000, 1_765_003_600_000, "Café\nBar", null)
        assertTrue(ics, "SUMMARY:Dinner\\, then\\; drinks\r\n" in ics)
        assertTrue(ics, "LOCATION:Café\\nBar\r\n" in ics)
        assertTrue(ics, "DTSTART:20251206T054640Z\r\n" in ics)
        val card = vCard("Ada, Countess", listOf("+31 6 1234"))
        assertTrue(card, "FN:Ada\\, Countess\r\n" in card)
        assertTrue(card, "TEL;TYPE=CELL:+31 6 1234\r\n" in card)
    }

    @Test
    fun largeEmojiCounts() {
        assertEquals(1, largeEmojiCount("👋"))
        assertEquals(1, largeEmojiCount("👋🏽"))
        assertEquals(2, largeEmojiCount("🇳🇱 👨‍👩‍👧"))
        assertEquals(3, largeEmojiCount("❤️❤️❤️"))
        assertEquals(0, largeEmojiCount("❤️❤️❤️❤️"))
        assertEquals(0, largeEmojiCount("hi 👋"))
        assertEquals(0, largeEmojiCount("1"))
        assertEquals(0, largeEmojiCount(""))
    }
}
