package chat.estuary.ui.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.graphics.Matrix
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import chat.estuary.resources.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import java.io.File

/**
 * [InlinePlayer] on Android (ExoPlayer). A downloaded video playing in place, without controls, filling [modifier] (cropped). Muted
 * and looping, or with [sound] once from the start (then [onEnded]). Pauses while the app is in
 * the background. [onProgress] gets how far it has played, 0 to 1.
 */
@Composable
fun AndroidInlinePlayer(
    path: String,
    sound: Boolean,
    modifier: Modifier = Modifier,
    onEnded: () -> Unit = {},
    onProgress: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val file = remember(path) { File(path) }
    val player = remember(file) {
        chat.estuary.media.Players.exoPlayer(context).apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            prepare()
            playWhenReady = true
        }
    }
    val currentOnEnded by rememberUpdatedState(onEnded)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) currentOnEnded()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, sound) {
        // With sound it takes the audio focus (pausing music); muted it leaves others alone.
        player.setAudioAttributes(AudioAttributes.DEFAULT, sound)
        player.volume = if (sound) 1f else 0f
        player.repeatMode = if (sound) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        if (sound || player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }
    if (onProgress != null) {
        val currentOnProgress by rememberUpdatedState(onProgress)
        LaunchedEffect(player) {
            while (true) {
                val duration = player.duration
                if (duration > 0) currentOnProgress((player.currentPosition.toFloat() / duration).coerceIn(0f, 1f))
                delay(100)
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> player.pause()
                Lifecycle.Event.ON_RESUME -> player.play()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    key(player) {
        AndroidView(
            factory = { viewContext ->
                // A TextureView, unlike a SurfaceView, can be clipped (to a circle).
                TextureView(viewContext).also { view ->
                    player.setVideoTextureView(view)
                    view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> view.centerCrop(player.videoSize) }
                    player.addListener(object : Player.Listener {
                        override fun onVideoSizeChanged(videoSize: VideoSize) = view.centerCrop(videoSize)
                    })
                }
            },
            modifier = modifier,
        )
    }
}

/** Scales the video (which a TextureView stretches to fill itself) back to its shape, cropped. */
private fun TextureView.centerCrop(size: VideoSize) {
    val viewW = width.toFloat()
    val viewH = height.toFloat()
    if (viewW <= 0f || viewH <= 0f || size.width <= 0 || size.height <= 0) return
    val videoAspect = size.width * size.pixelWidthHeightRatio / size.height
    val viewAspect = viewW / viewH
    val matrix = Matrix()
    if (videoAspect > viewAspect) {
        matrix.setScale(videoAspect / viewAspect, 1f, viewW / 2, viewH / 2)
    } else {
        matrix.setScale(1f, viewAspect / videoAspect, viewW / 2, viewH / 2)
    }
    setTransform(matrix)
}
