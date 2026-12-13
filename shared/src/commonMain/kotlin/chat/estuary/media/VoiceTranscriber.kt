package chat.estuary.media

import kotlinx.coroutines.flow.StateFlow

/** A voice note's text, as it's worked out on the device. */
sealed interface Transcript {
    data object Working : Transcript
    data class Text(val text: String) : Transcript
    data class Failed(val reason: TranscriptFailure) : Transcript
}

enum class TranscriptFailure { Unavailable, NoSpeech, Language, Other }

/**
 * Voice notes to text, on the device (Android's speech recognition). From
 * [chat.estuary.app.AppServices.transcriber]; [NoTranscriber] where there's none.
 */
interface VoiceTranscriber {
    /** Whether voice notes can be turned into text here. */
    val available: Boolean

    /** The transcripts so far, by the voice note's media source. */
    val transcripts: StateFlow<Map<String, Transcript>>

    /** Works out the text of the voice note at [path] (media source [source]). */
    suspend fun transcribe(source: String, path: String)
}

/** [VoiceTranscriber] where there is none (yet). */
object NoTranscriber : VoiceTranscriber {
    override val available = false
    override val transcripts: StateFlow<Map<String, Transcript>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
    override suspend fun transcribe(source: String, path: String) = Unit
}
