package com.example.estuary.ui.media

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.MediaInfo
import com.example.estuary.core.MediaKind
import com.example.estuary.core.MessageBody
import com.example.estuary.ui.common.mediaLabel
import com.example.estuary.ui.timeline.MessageText

/** Something to show full screen. */
sealed interface ViewerItem {
    val accountId: String
    val media: MediaInfo

    data class Image(override val accountId: String, override val media: MediaInfo) : ViewerItem
    data class Video(override val accountId: String, override val media: MediaInfo) : ViewerItem
}

/** Images up to this size download by themselves; bigger ones on a tap. */
private const val AUTO_DOWNLOAD_BYTES = 8L * 1024 * 1024

/** A media message inside its bubble: the picture, video, voice note or file, then its caption. */
@Composable
fun MediaContent(body: MessageBody.Media, accountId: String, onOpen: (ViewerItem) -> Unit) {
    val media = body.media
    Column {
        when {
            media == null -> Text(LocalResources.current.mediaLabel(body.kind), style = MaterialTheme.typography.bodyLarge)
            body.kind == MediaKind.IMAGE -> Picture(media, accountId, sticker = false) { onOpen(ViewerItem.Image(accountId, media)) }
            body.kind == MediaKind.STICKER -> Picture(media, accountId, sticker = true) { onOpen(ViewerItem.Image(accountId, media)) }
            body.kind == MediaKind.VIDEO -> VideoThumbnail(media, accountId) { onOpen(ViewerItem.Video(accountId, media)) }
            body.kind == MediaKind.AUDIO -> AudioPlayer(media, accountId)
            else -> FileRow(media, accountId, body.kind)
        }
        if (body.caption.isNotBlank() && body.kind != MediaKind.STICKER) {
            Spacer(Modifier.height(6.dp))
            MessageText(body.caption, null, MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun MediaInfo.aspect(): Float {
    val w = width?.toFloat() ?: return 4f / 3f
    val h = height?.toFloat()?.takeIf { it > 0f } ?: return 4f / 3f
    return (w / h).coerceIn(0.6f, 1.9f)
}

@Composable
private fun Picture(media: MediaInfo, accountId: String, sticker: Boolean, onClick: () -> Unit) {
    val small = (media.size?.toLong() ?: 0L) < AUTO_DOWNLOAD_BYTES
    val thumbnail = rememberMedia(accountId, media.thumbnail)
    val full = rememberMedia(accountId, media.source, auto = small || sticker)
    val file = full?.file ?: thumbnail?.file
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(if (sticker) 160.dp else 260.dp)
            .aspectRatio(media.aspect())
            .clip(RoundedCornerShape(12.dp))
            .background(if (sticker) Color.Transparent else MaterialTheme.colorScheme.surfaceVariant)
            .clickable { if (full?.file != null) onClick() else full?.start() },
    ) {
        if (file != null) {
            AsyncImage(
                model = file,
                contentDescription = media.filename,
                contentScale = if (sticker) ContentScale.Fit else ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        LoadBadge(full, media)
    }
}

/** Spinner while downloading, a download button for big files, retry after a failure. */
@Composable
private fun LoadBadge(handle: MediaHandle?, media: MediaInfo) {
    when (handle?.state) {
        MediaLoad.Loading -> CircularProgressIndicator(Modifier.size(36.dp), color = Color.White, strokeWidth = 3.dp)
        is MediaLoad.Failed -> FilledTonalIconButton(onClick = { handle.start() }) {
            Icon(Icons.Default.Refresh, stringResource(R.string.media_retry))
        }
        MediaLoad.Idle -> Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.55f), onClick = { handle.start() }) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Icon(painterResource(R.drawable.ic_download), null, tint = Color.White, modifier = Modifier.size(18.dp))
                formatSize(media.size)?.let { Text(" $it", color = Color.White, style = MaterialTheme.typography.labelLarge) }
            }
        }
        else -> Unit
    }
}

@Composable
private fun VideoThumbnail(media: MediaInfo, accountId: String, onClick: () -> Unit) {
    val thumbnail = rememberMedia(accountId, media.thumbnail)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(260.dp)
            .aspectRatio(media.aspect())
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black)
            .clickable(onClick = onClick),
    ) {
        thumbnail?.file?.let {
            AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.55f)) {
            Icon(Icons.Default.PlayArrow, stringResource(R.string.media_play), tint = Color.White, modifier = Modifier.padding(10.dp).size(32.dp))
        }
        media.durationMs?.let { ms ->
            Text(
                formatDuration(ms.toLong()),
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
}

/** Play / pause, a waveform (voice notes) or progress bar to seek in, and the time. */
@Composable
private fun AudioPlayer(media: MediaInfo, accountId: String) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val player = app.voicePlayer
    val playback by player.state.collectAsStateWithLifecycle()
    val handle = rememberMedia(accountId, media.source, auto = false)
    val current = playback.id == media.source
    var playWhenReady by remember { mutableStateOf(false) }
    val title = media.filename ?: stringResource(if (media.isVoice) R.string.media_voice else R.string.media_audio)
    LaunchedEffect(handle?.file, playWhenReady) {
        val file = handle?.file
        if (playWhenReady && file != null) {
            playWhenReady = false
            player.toggle(media.source, file, title)
        }
    }
    val progress = if (current && playback.durationMs > 0) playback.positionMs.toFloat() / playback.durationMs else 0f
    val content = LocalContentColor.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 220.dp, max = 280.dp)) {
        FilledTonalIconButton(onClick = {
            val file = handle?.file
            if (file != null) {
                player.toggle(media.source, file, title)
            } else {
                playWhenReady = true
                handle?.start()
            }
        }) {
            when {
                handle?.state == MediaLoad.Loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                current && playback.playing -> Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.media_pause))
                else -> Icon(Icons.Default.PlayArrow, stringResource(R.string.media_play))
            }
        }
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Waveform(
                samples = media.waveform,
                progress = progress,
                color = content,
                onSeek = { fraction -> if (current) player.seek(media.source, fraction) },
            )
            val shown = if (current && playback.playing) playback.positionMs else media.durationMs?.toLong() ?: playback.durationMs
            Text(
                formatDuration(shown),
                style = MaterialTheme.typography.labelSmall,
                color = content.copy(alpha = 0.7f),
            )
        }
    }
    (handle?.state as? MediaLoad.Failed)?.let {
        Text(it.message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
    }
}

/** Bars of the voice note's loudness (flat when unknown), filled up to [progress]. */
@Composable
private fun Waveform(samples: List<Float>, progress: Float, color: Color, onSeek: (Float) -> Unit) {
    val bars = if (samples.isEmpty()) List(40) { 0.3f } else resample(samples, 40)
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset -> onSeek(offset.x / size.width) }
            },
    ) {
        bars.forEachIndexed { i, level ->
            val played = (i + 0.5f) / bars.size <= progress
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(level.coerceIn(0.12f, 1f))
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (played) color else color.copy(alpha = 0.35f)),
            )
        }
    }
}

private fun resample(samples: List<Float>, count: Int): List<Float> = List(count) { i ->
    val from = i * samples.size / count
    val to = ((i + 1) * samples.size / count).coerceAtLeast(from + 1).coerceAtMost(samples.size)
    samples.subList(from, to).maxOrNull() ?: 0f
}

/** A document: icon, name and size; tapping downloads it and opens it in another app. */
@Composable
private fun FileRow(media: MediaInfo, accountId: String, kind: MediaKind) {
    val context = LocalContext.current
    val handle = rememberMedia(accountId, media.source, auto = false)
    var openWhenReady by remember { mutableStateOf(false) }
    LaunchedEffect(handle?.file, openWhenReady) {
        val file = handle?.file
        if (openWhenReady && file != null) {
            openWhenReady = false
            context.openFile(file, media.mimetype)
        }
    }
    val content = LocalContentColor.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(min = 200.dp, max = 300.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(content.copy(alpha = 0.08f))
            .clickable {
                val file = handle?.file
                if (file != null) context.openFile(file, media.mimetype) else {
                    openWhenReady = true
                    handle?.start()
                }
            }
            .padding(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp)) {
            if (handle?.state == MediaLoad.Loading) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
            } else {
                Icon(painterResource(R.drawable.ic_file), contentDescription = null, modifier = Modifier.size(32.dp))
            }
        }
        Column(Modifier.padding(start = 10.dp)) {
            Text(
                media.filename ?: LocalResources.current.mediaLabel(kind),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val details = listOfNotNull(
                formatSize(media.size),
                media.mimetype?.substringAfter('/')?.uppercase()?.take(8),
            ).joinToString(" · ")
            if (details.isNotEmpty()) {
                Text(details, style = MaterialTheme.typography.labelSmall, color = content.copy(alpha = 0.7f))
            }
            (handle?.state as? MediaLoad.Failed)?.let {
                Text(it.message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2)
            }
        }
    }
}
