package chat.estuary.desktop

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The ring of a call ringing here: two soft rising tones, then a pause, over and over, made
 * rather than shipped as a sound file. Plays on the default output while [start]ed.
 */
internal object RingTone {
    private const val RATE = 44_100f
    private var clip: Clip? = null

    fun start() {
        if (clip != null) return
        clip = runCatching {
            val samples = ring()
            val bytes = ByteArray(samples.size * 2)
            samples.forEachIndexed { i, s ->
                bytes[i * 2] = (s.toInt() and 0xFF).toByte()
                bytes[i * 2 + 1] = (s.toInt() shr 8).toByte()
            }
            AudioSystem.getClip().apply {
                open(AudioFormat(RATE, 16, 1, true, false), bytes, 0, bytes.size)
                loop(Clip.LOOP_CONTINUOUSLY)
            }
        }.getOrNull()
    }

    fun stop() {
        clip?.run {
            stop()
            close()
        }
        clip = null
    }

    /** One ring: 660 Hz then 880 Hz, 0.35 s each with soft edges, then 1.6 s of quiet. */
    private fun ring(): ShortArray {
        val tone = (0.35f * RATE).toInt()
        val gap = (0.08f * RATE).toInt()
        val pause = (1.6f * RATE).toInt()
        val out = ShortArray(tone * 2 + gap + pause)
        fun note(start: Int, hz: Double) {
            val fade = (0.03f * RATE).toInt()
            for (i in 0 until tone) {
                val edge = min(1.0, min(i, tone - 1 - i).toDouble() / fade)
                out[start + i] = (sin(2 * PI * hz * i / RATE) * edge * 0.25 * Short.MAX_VALUE).toInt().toShort()
            }
        }
        note(0, 660.0)
        note(tone + gap, 880.0)
        return out
    }
}
