package chat.estuary.media

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What plays: the item's id (its media source), and where it is. */
data class Playback(
    val id: String? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** How fast voice notes and audio play: one of [VoicePlayer.SPEEDS]. */
    val speed: Float = 1f,
)

/**
 * Plays one voice note or audio file at a time through [PlaybackService]. The service is bound
 * (and becomes a foreground service) only once the user taps play.
 */
class VoicePlayer(private val context: Context) {

    private val scope = MainScope()
    private var controller: MediaController? = null

    /** The chosen speed, kept across items and restarts (like WhatsApp's 1×/1.5×/2× button). */
    private val stored = context.getSharedPreferences("voice_player", Context.MODE_PRIVATE)
    private var speed = stored.getFloat("speed", 1f).takeIf { it in SPEEDS } ?: 1f

    private val _state = MutableStateFlow(Playback(speed = speed))
    val state: StateFlow<Playback> = _state.asStateFlow()

    /** Plays [file] as [id], or pauses / resumes it if it is the current one. */
    fun toggle(id: String, file: File, title: String) {
        scope.launch {
            val player = controller()
            if (player.currentMediaItem?.mediaId == id) {
                when {
                    player.isPlaying -> player.pause()
                    player.playbackState == Player.STATE_ENDED -> {
                        player.seekTo(0)
                        player.play()
                    }
                    else -> player.play()
                }
            } else {
                player.setMediaItem(
                    MediaItem.Builder()
                        .setMediaId(id)
                        .setUri(Uri.fromFile(file))
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                        .build(),
                )
                player.prepare()
                player.play()
            }
            publish()
        }
    }

    /** Jumps within the current item, `fraction` 0..1 of its length. */
    fun seek(id: String, fraction: Float) {
        val player = controller ?: return
        if (player.currentMediaItem?.mediaId != id || player.duration <= 0) return
        player.seekTo((player.duration * fraction.coerceIn(0f, 1f)).toLong())
        publish()
    }

    /** Goes to the next of [SPEEDS] (after the last, back to the first). */
    fun nextSpeed() {
        speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
        stored.edit().putFloat("speed", speed).apply()
        controller?.setPlaybackSpeed(speed)
        publish()
    }

    private suspend fun controller(): MediaController {
        controller?.let { return it }
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        val built = suspendCancellableCoroutine { continuation ->
            future.addListener(
                {
                    try {
                        continuation.resume(future.get())
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
        }
        built.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish()
        })
        controller = built
        built.setPlaybackSpeed(speed)
        // Progress while playing.
        scope.launch {
            while (true) {
                delay(100)
                if (built.isPlaying) publish()
            }
        }
        return built
    }

    private fun publish() {
        val player = controller ?: return
        _state.value = Playback(
            id = player.currentMediaItem?.mediaId,
            playing = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.coerceAtLeast(0),
            speed = speed,
        )
    }

    companion object {
        val SPEEDS = listOf(1f, 1.5f, 2f)
    }
}
