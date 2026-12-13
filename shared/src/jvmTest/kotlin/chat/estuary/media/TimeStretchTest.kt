package chat.estuary.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class TimeStretchTest {

    /** Two seconds of a voice-like tone (150 Hz with a harmonic), fed in pieces. */
    private fun play(speed: Float, channels: Int = 1): ShortArray {
        val rate = 48_000
        val stretch = TimeStretch(rate, channels).also { it.speed = speed }
        val tone = ShortArray(rate * 2 * channels) { i ->
            val t = (i / channels).toDouble() / rate
            ((sin(2 * PI * 150 * t) * 6_000) + (sin(2 * PI * 300 * t) * 2_000)).toInt().toShort()
        }
        val out = ArrayList<Short>()
        var i = 0
        while (i < tone.size) {
            val end = minOf(i + 1_920 * channels, tone.size)
            out += stretch.process(tone.copyOfRange(i, end)).toList()
            i = end
        }
        out += stretch.flush().toList()
        return out.toShortArray()
    }

    @Test
    fun normalSpeedPassesThrough() {
        assertEquals(96_000, play(1f).size)
    }

    @Test
    fun fasterIsShorterBySpeed() {
        for (speed in listOf(1.5f, 2f)) {
            val expected = 96_000 / speed
            val size = play(speed).size
            // Within 2% (the last bit is flushed unchanged).
            assertTrue("$speed×: $size samples, ~$expected expected", abs(size - expected) / expected < 0.02)
        }
    }

    @Test
    fun keepsChannelsTogetherAndTheToneUnclipped() {
        val out = play(1.5f, channels = 2)
        assertEquals(0, out.size % 2)
        // Left and right stay identical (the same input on both).
        for (i in out.indices step 2) assertEquals(out[i], out[i + 1])
        assertTrue(out.maxOf { abs(it.toInt()) } <= 8_000)
    }
}
