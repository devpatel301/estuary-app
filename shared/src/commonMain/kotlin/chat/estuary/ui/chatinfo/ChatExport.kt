package chat.estuary.ui.chatinfo

import chat.estuary.platform.localToday
import chat.estuary.platform.writeText
import chat.estuary.platform.rememberDocumentCreator
import chat.estuary.platform.localDateTimeText
import chat.estuary.platform.extensionForMimeType
import chat.estuary.platform.isFile
import chat.estuary.platform.writeZip
import chat.estuary.platform.ZipItem
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.app.AppServices
import org.jetbrains.compose.resources.getString
import chat.estuary.ui.common.with
import chat.estuary.platform.toast
import chat.estuary.app.LocalApp
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import chat.estuary.core.ChatRef
import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.TimelineEvent
import chat.estuary.core.TimelineItem
import chat.estuary.core.TimelineItemContent
import chat.estuary.core.itemsFlow
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.eventContentUiText
import chat.estuary.ui.common.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/**
 * Exports a chat to a file: every message from the start (older ones are loaded first, which
 * takes a while in a long Matrix room), as a text file like WhatsApp's, or a zip with the text
 * and the chat's files that are already on the phone. It can stop early and save what it has.
 */
@Composable
fun ExportChatSheet(chat: ChatRef, name: String, onDismiss: () -> Unit) {
    val platform = LocalApp.current.platform
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var withMedia by remember { mutableStateOf(false) }
    var loaded by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf<Job?>(null) }
    // Set to stop loading older messages and write what is loaded.
    var stopEarly by remember { mutableStateOf(false) }

    val write: (String?) -> Unit = write@{ uri ->
        if (uri == null) return@write
        running = scope.launch {
            val result = runCatching {
                exportChat(app, chat, name, withMedia, uri, onLoaded = { loaded = it }, stop = { stopEarly })
            }
            running = null
            platform.toast(result.fold({ count -> Res.plurals.export_done.with(count, count) }, { Res.string.export_failed.with() }), long = true)
            if (result.isSuccess) onDismiss()
        }
    }

    val saveText = rememberDocumentCreator("text/plain", write)
    val saveZip = rememberDocumentCreator("application/zip", write)
    val save = { suggested: String -> if (withMedia) saveZip(suggested) else saveText(suggested) }

    SheetDialog(
        onDismissRequest = { if (running == null) onDismiss() },
        icon = { Icon(painterResource(Res.drawable.ic_file), null) },
        title = { Text(stringResource(Res.string.export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (running == null) {
                    Text(stringResource(Res.string.export_intro))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { withMedia = !withMedia },
                    ) {
                        Checkbox(checked = withMedia, onCheckedChange = { withMedia = it })
                        Column {
                            Text(stringResource(Res.string.export_with_media))
                            Text(
                                stringResource(Res.string.export_with_media_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    Text(stringResource(if (stopEarly) Res.string.export_writing else Res.string.export_loading, loaded))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (running == null) {
                TextButton(onClick = {
                    stopEarly = false
                    loaded = 0
                    val stamp = localToday()
                    val base = "${safeName(name)} $stamp"
                    save(if (withMedia) "$base.zip" else "$base.txt")
                }) { Text(stringResource(Res.string.export_action)) }
            } else if (!stopEarly) {
                TextButton(onClick = { stopEarly = true }) { Text(stringResource(Res.string.export_stop)) }
            }
        },
        dismissButton = if (running == null) {
            { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } }
        } else {
            null
        },
    )
}

/** Most backward paginations tried (a very long room stops there and saves what it has). */
private const val MAX_PAGES = 5_000

/** Writes chat [chat] to [uri]; returns how many messages were written. */
private suspend fun exportChat(
    app: AppServices,
    chat: ChatRef,
    name: String,
    withMedia: Boolean,
    uri: String,
    onLoaded: (Int) -> Unit,
    stop: () -> Boolean,
): Int {
    val core = app.core.get()
    val timeline = core.openTimeline(chat)
    try {
        var items: List<TimelineItem> = emptyList()
        coroutineScope {
            val watch = launch {
                timeline.itemsFlow().collect { current ->
                    items = current
                    onLoaded(current.count { it.content is TimelineItemContent.Event })
                }
            }
            var pages = 0
            while (!stop() && pages < MAX_PAGES) {
                pages++
                if (timeline.paginateBackwards()) break
            }
            // The last batch of items to arrive.
            delay(300)
            watch.cancel()
        }
        val events = items.mapNotNull { (it.content as? TimelineItemContent.Event)?.event }
        // Written in the cache first, then copied to the file the user chose.
        val temp = app.platform.tempFile("export", if (withMedia) "zip" else "txt")
        try {
            if (withMedia) {
                writeZip(temp, zipItems(app, chat, name, events))
            } else {
                writeText(temp, transcript(name, events, attachments = emptyMap()))
            }
            app.platform.copyToUri(temp, uri)
        } finally {
            app.platform.deleteFile(temp)
        }
        return events.size
    } finally {
        timeline.destroy()
    }
}

/** The chat's files (those on the device) and its transcript, as ZIP entries. */
private suspend fun zipItems(
    app: AppServices,
    chat: ChatRef,
    name: String,
    events: List<TimelineEvent>,
): List<ZipItem> {
    val items = ArrayList<ZipItem>()
    val core = app.core.get()
    val attachments = HashMap<TimelineEvent, String>()
    val used = HashSet<String>()
    for (event in events) {
        val body = (event.content as? EventContent.Message)?.body as? MessageBody.Media ?: continue
        val media = body.media ?: continue
        val path = core.cachedMediaPath(chat.accountId, media.source) ?: continue
        if (!isFile(path)) continue
        val wanted = media.filename?.let(::safeName)?.takeIf { it.isNotBlank() }
            ?: "${body.kind.name.lowercase()}-${event.timestampMs}${extensionOf(media.mimetype)}"
        var entry = wanted
        var n = 1
        while (!used.add(entry)) {
            entry = wanted.substringBeforeLast('.', wanted) + " (${n++})" + wanted.substringAfterLast('.', "").let { if (it.isEmpty() || it == wanted) "" else ".$it" }
        }
        items += ZipItem(entry, path = path)
        attachments[event] = entry
    }
    items += ZipItem("${safeName(name)}.txt", bytes = transcript(name, events, attachments).encodeToByteArray())
    return items
}

/** The chat as text: a line per message, `[date, time] Sender: text`. */
private suspend fun transcript(name: String, events: List<TimelineEvent>, attachments: Map<TimelineEvent, String>): String {
    val you = getString(Res.string.export_you)
    return buildString {
        append(getString(Res.string.export_header, name)).append('\n').append('\n')
        for (event in events) {
            append('[').append(localDateTimeText(event.timestampMs.toLong())).append("] ")
            val text = eventContentUiText(event.content, event.isOwn).load()
            if (event.content is EventContent.Message) {
                append(if (event.isOwn) you else event.senderName ?: event.senderId).append(": ")
            }
            append(text.replace("\n", "\n    "))
            attachments[event]?.let { append(" <").append(getString(Res.string.export_attached, it)).append('>') }
            append('\n')
        }
    }
}

private fun safeName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(80).ifEmpty { "chat" }

private fun extensionOf(mimetype: String?): String =
    mimetype?.let(::extensionForMimeType)?.let { ".$it" } ?: ""
