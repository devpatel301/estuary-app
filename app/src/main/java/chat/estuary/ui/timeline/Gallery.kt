package chat.estuary.ui.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import chat.estuary.core.EventContent
import chat.estuary.core.MediaKind
import chat.estuary.core.MessageBody
import chat.estuary.core.SendState
import chat.estuary.core.TimelineEvent
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.formatTime
import chat.estuary.ui.media.ViewerItem
import chat.estuary.ui.media.rememberMedia

// Photos and videos sent together (a WhatsApp album, or several picked at once on either network)
// show as one grid, like WhatsApp: four or more in a row from one person, without captions or
// replies, each within a minute of the one before. Tapping a tile opens it in the viewer, which
// swipes on through the chat's photos; a long press acts on that one.

/** Fewer than this many in a row stay separate messages. */
private const val GALLERY_MIN = 4

/** Each photo of a gallery comes at most this long after the one before. */
private const val GALLERY_WINDOW_MS = 60_000L

/** A photo or video that can be part of a gallery. */
private fun TimelineEvent.galleryMedia(): MessageBody.Media? {
    val body = (content as? EventContent.Message)?.body as? MessageBody.Media ?: return null
    val media = body.media ?: return null
    val ok = (body.kind == MediaKind.IMAGE || (body.kind == MediaKind.VIDEO && !media.isRound)) &&
        body.caption.isBlank() && !media.viewOnce && inReplyTo == null && thread == null &&
        eventId != null && sendState == SendState.Sent
    return body.takeIf { ok }
}

/** [rows] with runs of photos sent together made [TimelineRow.Gallery]s. */
internal fun withGalleries(rows: List<TimelineRow>): List<TimelineRow> {
    val out = ArrayList<TimelineRow>(rows.size)
    var run = ArrayList<TimelineRow.Bubble>()
    fun flush() {
        if (run.size >= GALLERY_MIN) {
            val first = run.first()
            out += TimelineRow.Gallery(
                key = "gallery:${first.key}",
                events = run.map { it.event },
                groupStart = first.groupStart,
                groupEnd = run.last().groupEnd,
                showSender = first.showSender,
                avatarSlot = first.avatarSlot,
            )
        } else {
            out += run
        }
        run = ArrayList()
    }
    for (row in rows) {
        val bubble = row as? TimelineRow.Bubble
        val previous = run.lastOrNull()?.event
        val joins = bubble != null && bubble.event.galleryMedia() != null && (
            previous == null || (
                previous.senderId == bubble.event.senderId &&
                    bubble.event.timestampMs.toLong() - previous.timestampMs.toLong() in 0..GALLERY_WINDOW_MS
                )
            )
        if (joins) {
            run += bubble!!
            continue
        }
        flush()
        if (bubble != null && bubble.event.galleryMedia() != null) run += bubble else out += row
    }
    flush()
    return out
}

/** A [TimelineRow.Gallery]: the sender, a 2×2 grid ("+N" on the last tile), the time. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GalleryRow(
    row: TimelineRow.Gallery,
    accountId: String,
    onOpen: (TimelineEvent, ViewerItem) -> Unit,
    onLongPress: (TimelineEvent) -> Unit,
) {
    val first = row.events.first()
    val own = first.isOwn
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(top = if (row.groupStart) 8.dp else 2.dp)) {
        if (row.avatarSlot && row.groupEnd) {
            InitialsAvatar(
                name = first.senderName ?: first.senderId,
                id = first.senderId,
                size = 30.dp,
                avatarUrl = first.senderAvatar,
                accountId = accountId,
                modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 2.dp).clip(CircleShape),
            )
        }
        Column(
            horizontalAlignment = if (own) Alignment.End else Alignment.Start,
            modifier = Modifier.fillMaxWidth().padding(start = if (row.avatarSlot) 38.dp else 0.dp),
        ) {
            if (row.showSender) {
                Text(
                    first.senderName ?: first.senderId,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                )
            }
            val shown = row.events.take(GALLERY_MIN)
            val more = row.events.size - shown.size
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.width(260.dp).clip(RoundedCornerShape(14.dp)),
            ) {
                shown.chunked(2).forEachIndexed { r, pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        pair.forEachIndexed { c, event ->
                            val body = event.galleryMedia() ?: return@forEachIndexed
                            val media = body.media ?: return@forEachIndexed
                            val video = body.kind == MediaKind.VIDEO
                            val handle = rememberMedia(accountId, media.thumbnail ?: media.source)
                            val item = remember(media) {
                                if (video) ViewerItem.Video(accountId, media) else ViewerItem.Image(accountId, media)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .background(colors.surfaceVariant)
                                    .combinedClickable(onClick = { onOpen(event, item) }, onLongClick = { onLongPress(event) }),
                            ) {
                                handle?.file?.let { file ->
                                    coil3.compose.AsyncImage(
                                        model = file,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                if (video) {
                                    Icon(
                                        Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(36.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape),
                                    )
                                }
                                if (r == 1 && c == 1 && more > 0) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)),
                                    ) {
                                        Text("+$more", color = Color.White, style = MaterialTheme.typography.headlineMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Text(
                remember(row.events.last().timestampMs) { formatTime(row.events.last().timestampMs) },
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}
