package chat.estuary.ui.media

import android.graphics.Matrix
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import chat.estuary.R
import chat.estuary.core.MediaInfo
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.io.File

/**
 * A downloaded video playing in place, without controls, filling [modifier] (cropped). Muted
 * and looping, or with [sound] once from the start (then [onEnded]). Pauses while the app is in
 * the background. [onProgress] gets how far it has played, 0 to 1.
 */
@Composable
fun InlinePlayer(
    file: File,
    sound: Boolean,
    modifier: Modifier = Modifier,
    onEnded: () -> Unit = {},
    onProgress: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val player = remember(file) {
        ExoPlayer.Builder(context).build().apply {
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

/**
 * A round video note (WhatsApp), like WhatsApp shows it: a circle that plays muted and looping
 * once downloaded; a tap plays it from the start with sound, another tap mutes it again.
 */
@Composable
fun RoundVideo(media: MediaInfo, accountId: String) {
    val auto = rememberAutoDownload(MediaCategory.Video, media)
    val thumbnail = rememberMedia(accountId, media.thumbnail)
    val video = rememberMedia(accountId, media.source, auto = auto)
    var sound by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    val file = video?.file
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(220.dp)
            .clip(CircleShape)
            .background(Color.Black)
            .clickable {
                if (file == null) {
                    video?.start()
                } else {
                    sound = !sound
                }
            },
    ) {
        thumbnail?.file?.let {
            AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (file != null) {
            InlinePlayer(
                file,
                sound = sound,
                modifier = Modifier.fillMaxSize(),
                onEnded = { sound = false },
                onProgress = { progress = it },
            )
            if (sound) {
                CircularProgressIndicator(
                    progress = { progress },
                    color = Color.White,
                    trackColor = Color.Transparent,
                    strokeWidth = 3.dp,
                    modifier = Modifier.fillMaxSize().padding(2.dp),
                )
            } else {
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.55f),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_volume_off),
                        stringResource(R.string.media_tap_for_sound),
                        tint = Color.White,
                        modifier = Modifier.padding(6.dp).size(16.dp),
                    )
                }
            }
        } else {
            LoadBadge(video, media)
        }
        if (file == null || !sound) {
            media.durationMs?.let { ms ->
                Text(
                    formatDuration(ms.toLong()),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 14.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * A GIF (on WhatsApp, a video marked to play like one): plays muted and looping in place once
 * downloaded, without controls; a tap opens it full screen.
 */
@Composable
fun GifVideo(media: MediaInfo, accountId: String, received: Boolean, aspect: Float, onOpen: () -> Unit) {
    // GIFs are small, and are pictures to people: the photo setting applies.
    val auto = rememberAutoDownload(MediaCategory.Photo, media)
    val thumbnail = rememberMedia(accountId, media.thumbnail)
    val video = rememberMedia(accountId, media.source, auto = auto)
    SaveToGalleryWhenDownloaded(video, accountId, media, received, "video/mp4")
    val file = video?.file
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(260.dp)
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable { if (file != null) onOpen() else video?.start() },
    ) {
        thumbnail?.file?.let {
            AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (file != null) {
            InlinePlayer(file, sound = false, modifier = Modifier.fillMaxSize())
        } else {
            when (video?.state) {
                MediaLoad.Idle -> Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f)) {
                    Icon(Icons.Default.PlayArrow, stringResource(R.string.media_play), tint = Color.White, modifier = Modifier.padding(10.dp).size(32.dp))
                }
                else -> LoadBadge(video, media)
            }
        }
        Text(
            stringResource(R.string.media_gif),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
