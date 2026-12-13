package chat.estuary.media

import chat.estuary.core.AudioDecoder
import chat.estuary.prefs.KeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread

/**
 * [AudioPlayer] on the desktop: the core decodes ([AudioDecoder]: Ogg/Opus voice notes, MP3,
 * AAC, FLAC, …) and Java's sound output plays it, on a thread of its own; [TimeStretch] speeds it
 * up. The speed is kept in [stored].
 */
class DesktopAudioPlayer(private val scope: CoroutineScope, private val stored: KeyValueStore) : AudioPlayer {

    private var speed = stored.getFloat(SPEED, 1f).takeIf { it in AudioPlayer.SPEEDS } ?: 1f
    private val _state = MutableStateFlow(Playback(speed = speed))
    override val state: StateFlow<Playback> = _state.asStateFlow()

    private val lock = Any()
    private var current: Session? = null
    private var ticker: Job? = null

    override fun toggle(id: String, path: String, title: String) {
        synchronized(lock) {
            val session = current
            if (session != null && session.id == id && !session.failed) {
                when {
                    session.ended -> session.restart()
                    session.paused -> session.resume()
                    else -> session.pause()
                }
            } else {
                session?.stop()
                current = Session(id, path).also { it.start() }
            }
        }
        publish()
        watch()
    }

    override fun seek(id: String, fraction: Float) {
        synchronized(lock) {
            val session = current?.takeIf { it.id == id } ?: return
            session.seekTo((session.durationMs * fraction.coerceIn(0f, 1f)).toLong())
        }
        publish()
    }

    override fun nextSpeed() {
        speed = AudioPlayer.SPEEDS[(AudioPlayer.SPEEDS.indexOf(speed) + 1) % AudioPlayer.SPEEDS.size]
        stored.edit { putFloat(SPEED, speed) }
        synchronized(lock) { current?.setSpeed(speed) }
        publish()
    }

    /** Progress while playing. */
    private fun watch() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                publish()
                delay(100)
                val playing = synchronized(lock) { current?.let { !it.paused && !it.ended } == true }
                if (!playing) {
                    publish()
                    break
                }
            }
        }
    }

    private fun publish() {
        val session = synchronized(lock) { current }
        _state.value = if (session == null) {
            Playback(speed = speed)
        } else {
            Playback(
                id = session.id,
                playing = !session.paused && !session.ended && !session.failed,
                positionMs = session.positionMs(),
                durationMs = session.durationMs,
                speed = speed,
            )
        }
    }

    /** One file playing (or paused, or ended). */
    private inner class Session(val id: String, private val path: String) {
        @Volatile var paused = false
        @Volatile var ended = false
        @Volatile var failed = false
        @Volatile private var stopped = false
        @Volatile private var pendingSeek = -1L
        @Volatile private var stretchSpeed = speed

        @Volatile var durationMs = 0L
            private set

        private var line: SourceDataLine? = null
        private var rate = 48_000

        // Position = where it was at the last seek or speed change, plus what played since.
        @Volatile private var baseMs = 0L
        @Volatile private var baseFrames = 0L

        fun start() {
            thread(name = "audio-player", isDaemon = true) { play() }
        }

        private fun play() {
            try {
                AudioDecoder.open(path).use { decoder ->
                    rate = decoder.sampleRate().toInt()
                    val channels = decoder.channels().toInt()
                    durationMs = decoder.durationMs()?.toLong() ?: 0L
                    val format = AudioFormat(rate.toFloat(), 16, channels, true, false)
                    val output = AudioSystem.getSourceDataLine(format)
                    // About a fifth of a second buffered: pausing and seeking answer quickly.
                    output.open(format, rate * channels * 2 / 5)
                    line = output
                    val stretch = TimeStretch(rate, channels)
                    output.start()
                    while (!stopped) {
                        val seekMs = pendingSeek
                        if (seekMs >= 0) {
                            pendingSeek = -1
                            decoder.seek(seekMs.toULong())
                            output.flush()
                            stretch.reset()
                            rebase(seekMs)
                            ended = false
                        }
                        if (paused || ended) {
                            Thread.sleep(20)
                            continue
                        }
                        val bytes = decoder.nextChunk()
                        if (bytes.isEmpty()) {
                            output.write(stretch.flush())
                            output.drain()
                            ended = true
                            continue
                        }
                        stretch.speed = stretchSpeed
                        output.write(stretch.process(bytes.toShorts()))
                    }
                    output.stop()
                    output.close()
                }
            } catch (e: Exception) {
                failed = true
            } finally {
                publish()
            }
        }

        fun pause() {
            paused = true
            line?.stop()
        }

        fun resume() {
            line?.start()
            paused = false
        }

        fun restart() {
            seekTo(0)
            ended = false
            resume()
        }

        fun seekTo(ms: Long) {
            pendingSeek = ms
            rebase(ms)
        }

        fun setSpeed(value: Float) {
            rebase(positionMs())
            stretchSpeed = value
        }

        fun stop() {
            stopped = true
            // Frees the thread if it waits to write into a full, paused line.
            line?.flush()
            line?.close()
        }

        fun positionMs(): Long {
            if (ended) return durationMs
            val played = (line?.longFramePosition ?: 0L) - baseFrames
            val ms = baseMs + (played * 1000 * stretchSpeed / rate).toLong()
            return if (durationMs > 0) ms.coerceIn(0, durationMs) else ms
        }

        private fun rebase(ms: Long) {
            baseMs = ms
            baseFrames = line?.longFramePosition ?: 0L
        }

        private fun SourceDataLine.write(samples: ShortArray) {
            if (samples.isEmpty()) return
            val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            bytes.asShortBuffer().put(samples)
            write(bytes.array(), 0, samples.size * 2)
        }
    }

    private companion object {
        const val SPEED = "speed"

        fun ByteArray.toShorts(): ShortArray {
            val shorts = ShortArray(size / 2)
            ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return shorts
        }
    }
}
