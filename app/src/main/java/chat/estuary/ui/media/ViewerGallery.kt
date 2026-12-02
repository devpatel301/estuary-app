package chat.estuary.ui.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import chat.estuary.EstuaryApplication
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.EventContent
import chat.estuary.core.GalleryItem
import chat.estuary.core.GalleryKind
import chat.estuary.core.MediaKind
import chat.estuary.core.MessageBody
import chat.estuary.core.TimelineEvent

/** One page of the media viewer: a photo or video, and who sent it when (when known). */
internal data class ViewerPage(
    /** The message's event id: unique among the pages. */
    val key: String,
    val item: ViewerItem,
    val senderName: String? = null,
    val isOwn: Boolean = false,
    val timestampMs: ULong? = null,
)

/** The page of [item], opened from the message [from] (if known). */
internal fun viewerPageOf(item: ViewerItem, from: TimelineEvent?): ViewerPage = ViewerPage(
    key = from?.eventId ?: TAPPED_KEY,
    item = item,
    senderName = from?.let { it.senderName ?: it.senderId },
    isOwn = from?.isOwn == true,
    timestampMs = from?.timestampMs,
)

/**
 * Whether the chat's gallery lists the photo or video of [from]: a sent photo or video, not a
 * sticker or a view-once one.
 */
internal fun inGallery(from: TimelineEvent?): Boolean {
    if (from?.eventId == null) return false
    val body = (from.content as? EventContent.Message)?.body as? MessageBody.Media ?: return false
    val media = body.media ?: return false
    return (body.kind == MediaKind.IMAGE || body.kind == MediaKind.VIDEO) && !media.viewOnce
}

/**
 * A chat's photos and videos for the viewer, newest first, a page at a time from the chat's
 * gallery (the Media tab of "Media, links and docs").
 */
internal class ChatMedia(private val app: EstuaryApplication, private val chat: ChatRef) {
    var pages by mutableStateOf<List<ViewerPage>>(emptyList())
        private set

    /** Nothing older to load (the start of the chat, or loading failed). */
    var done by mutableStateOf(false)
        private set

    private var next: String? = null
    private var loading = false

    /** Time of the oldest message loaded so far. */
    private var oldestMs: ULong? = null

    /** Loads the next (older) page; false if nothing could be loaded. */
    suspend fun loadOlder(): Boolean {
        if (loading || done) return false
        loading = true
        return try {
            val page = app.core.get().chatGallery(chat, GalleryKind.MEDIA, next, PAGE_SIZE)
            page.items.lastOrNull()?.let { oldestMs = it.timestampMs }
            val known = pages.mapTo(HashSet()) { it.key }
            pages = pages + page.items.mapNotNull { it.toViewerPage(chat.accountId) }.filter { known.add(it.key) }
            next = page.next
            done = page.next == null
            true
        } catch (_: CoreException) {
            done = true
            false
        } finally {
            loading = false
        }
    }

    /**
     * Loads pages until [page]'s message turns up, and puts [page] (as it was opened) in its
     * place. Its index, or `null` if the gallery doesn't have it (not loaded or indexed), or not
     * within the first few pages.
     */
    suspend fun find(page: ViewerPage): Int? {
        repeat(MAX_SEARCH_PAGES) {
            if (!loadOlder()) return null
            val index = pages.indexOfFirst { it.key == page.key }
            if (index >= 0) {
                pages = pages.toMutableList().also { it[index] = page }
                return index
            }
            if (done) return null
            // Already past it in time (with some leeway for servers' clocks): it isn't listed.
            val sent = page.timestampMs?.toLong() ?: return@repeat
            val oldest = oldestMs?.toLong() ?: return@repeat
            if (oldest + CLOCK_LEEWAY_MS < sent) return null
        }
        return null
    }
}

private fun GalleryItem.toViewerPage(accountId: String): ViewerPage? {
    val media = this.body as? MessageBody.Media ?: return null
    val info = media.media?.takeIf { !it.viewOnce } ?: return null
    val item = when (media.kind) {
        MediaKind.IMAGE -> ViewerItem.Image(accountId, info)
        MediaKind.VIDEO -> ViewerItem.Video(accountId, info)
        else -> return null
    }
    return ViewerPage(eventId, item, senderName, isOwn, timestampMs)
}

/** Key of a page whose message has no event id yet (still being sent). */
private const val TAPPED_KEY = "viewer:tapped"

/** Gallery items per request (the most the core gives at once). */
private const val PAGE_SIZE = 100u

/** Pages to look through for the opened photo or video before showing it on its own. */
private const val MAX_SEARCH_PAGES = 10

private const val CLOCK_LEEWAY_MS = 60 * 60 * 1000L
