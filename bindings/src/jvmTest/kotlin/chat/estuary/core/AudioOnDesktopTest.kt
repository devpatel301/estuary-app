package chat.estuary.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin

/** The core's voice note writer and audio decoder through the Kotlin bindings, on the desktop JVM. */
class AudioOnDesktopTest {

    @Test
    fun recordsAndPlaysBackAVoiceNote() {
        val dir = Files.createTempDirectory("estuary-audio").toFile()
        try {
            val path = dir.resolve("note.ogg").path
            val rate = 48_000
            // Two seconds of a tone, written as a microphone would give it: 20 ms at a time.
            val tone = ByteBuffer.allocate(rate * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until rate * 2) tone.putShort((sin(2 * PI * 220 * i / rate) * 8_000).toInt().toShort())
            VoiceNoteWriter.create(path).use { writer ->
                tone.array().toList().chunked(1_920).forEach { writer.write(it.toByteArray()) }
                assertEquals(2_000uL, writer.finish())
            }
            AudioDecoder.open(path).use { decoder ->
                assertEquals(rate.toUInt(), decoder.sampleRate())
                assertEquals(1u, decoder.channels())
                var bytes = 0
                while (true) {
                    val chunk = decoder.nextChunk()
                    if (chunk.isEmpty()) break
                    bytes += chunk.size
                }
                assertEquals(rate * 2 * 2, bytes)
                decoder.seek(1_500uL)
                val rest = generateSequence { decoder.nextChunk().takeIf { it.isNotEmpty() } }.sumOf { it.size } / 2
                assertTrue("half a second left: $rest", rest in rate / 2 - 1_000..rate / 2 + 1_000)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
