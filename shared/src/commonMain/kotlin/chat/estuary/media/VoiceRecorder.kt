package chat.estuary.media

import kotlinx.coroutines.CoroutineScope

/** A finished voice note: Ogg/Opus at [path], with 64 loudness values (0..1) for its waveform. */
data class Recording(val path: String, val durationMs: Long, val waveform: List<Float>)

/**
 * Records a voice note: Opus in Ogg, 48 kHz mono, like WhatsApp's own voice notes (Matrix
 * clients play it too). Each app records its own way; from
 * [chat.estuary.app.AppServices.voiceRecorder].
 */
interface VoiceRecorder {
    /** The latest loudness, 0..1, for the recording indicator. */
    val level: Float

    val elapsedMs: Long

    /** Starts recording (its sampling runs in [scope]); `false` if the microphone can't be used. */
    fun start(scope: CoroutineScope): Boolean

    /** Stops and returns the note, or `null` if it was too short or failed. */
    fun stop(): Recording?

    fun cancel()

    companion object {
        /** Shorter notes are dropped (a tap, not a recording). */
        const val MIN_MS = 800L

        /** Loudness values a note's waveform has. */
        const val WAVEFORM_SAMPLES = 64

        /** [values] (one per 100 ms) as [count] values: the loudest of each stretch. */
        fun waveform(values: List<Float>, count: Int = WAVEFORM_SAMPLES): List<Float> {
            if (values.isEmpty()) return List(count) { 0f }
            return List(count) { i ->
                val from = i * values.size / count
                val to = ((i + 1) * values.size / count).coerceAtLeast(from + 1).coerceAtMost(values.size)
                values.subList(from, to).max()
            }
        }
    }
}
