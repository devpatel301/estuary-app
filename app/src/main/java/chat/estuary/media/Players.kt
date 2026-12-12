package chat.estuary.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

/**
 * Video players with a small buffer. ExoPlayer's default buffers up to 50 seconds or about
 * 130 MB of video, in the Java heap: a high-bitrate phone video read from local storage fills
 * that at once, and two players (the viewer keeps its neighbours ready; chats play GIFs and
 * videos in place) ran the app out of memory. Estuary plays files already on the phone, so a
 * few seconds ahead is plenty.
 */
object Players {
    @OptIn(UnstableApi::class)
    fun exoPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, PLAYBACK_BUFFER_MS, REBUFFER_MS)
                .setTargetBufferBytes(TARGET_BUFFER_BYTES)
                // The size limit wins over the durations: a 4K video's seconds are large.
                .setPrioritizeTimeOverSizeThresholds(false)
                .build(),
        )
        .build()

    private const val MIN_BUFFER_MS = 5_000
    private const val MAX_BUFFER_MS = 15_000
    private const val PLAYBACK_BUFFER_MS = 1_000
    private const val REBUFFER_MS = 2_000
    private const val TARGET_BUFFER_BYTES = 16 * 1024 * 1024
}
