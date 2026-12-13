package chat.estuary.media

import android.content.Context
import java.io.File

/** [VoiceTranscriber] on Android: its on-device speech recognition ([Transcriber]). */
class AndroidTranscriber(private val context: Context) : VoiceTranscriber {
    override val available: Boolean get() = Transcriber.available(context)
    override val transcripts = Transcriber.transcripts
    override suspend fun transcribe(source: String, path: String) = Transcriber.transcribe(context, source, File(path))
}
