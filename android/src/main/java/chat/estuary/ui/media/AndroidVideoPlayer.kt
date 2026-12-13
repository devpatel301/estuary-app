package chat.estuary.ui.media

import android.net.Uri
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import java.io.File

/**
 * Plays a downloaded video with the standard controls. [onControls]: they were shown or hidden (a
 * tap on the video does that, and they hide by themselves while it plays).
 */
@Composable
internal fun AndroidVideoPlayer(path: String, loop: Boolean, onControls: (Boolean) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember { chat.estuary.media.Players.exoPlayer(context) }
    val controls by rememberUpdatedState(onControls)
    DisposableEffect(path) {
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
        player.prepare()
        player.playWhenReady = true
        // GIFs play over and over, as GIFs do.
        if (loop) player.repeatMode = Player.REPEAT_MODE_ONE
        onDispose { player.release() }
    }
    AndroidView(
        factory = {
            PlayerView(it).apply {
                this.player = player
                setControllerVisibilityListener(
                    PlayerView.ControllerVisibilityListener { visibility -> controls(visibility == View.VISIBLE) },
                )
            }
        },
        onRelease = { it.setControllerVisibilityListener(null as PlayerView.ControllerVisibilityListener?) },
        modifier = modifier.fillMaxSize(),
    )
}
