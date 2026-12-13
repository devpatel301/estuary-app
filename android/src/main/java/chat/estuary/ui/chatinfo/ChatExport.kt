package chat.estuary.ui.chatinfo

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.EventContent
import chat.estuary.core.MessageBody
import chat.estuary.core.TimelineEvent
import chat.estuary.core.TimelineItem
import chat.estuary.core.TimelineItemContent
import chat.estuary.core.itemsFlow
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.eventContentText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exports a chat to a file: every message from the start (older ones are loaded first, which
 * takes a while in a long Matrix room), as a text file like WhatsApp's, or a zip with the text
 * and the chat's files that are already on the phone. It can stop early and save what it has.
 */
@Composable
fun ExportChatSheet(chat: ChatRef, name: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var withMedia by remember { mutableStateOf(false) }
    var loaded by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf<Job?>(null) }
    // Set to stop loading older messages and write what is loaded.
    var stopEarly by remember { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(
        if (withMedia) ActivityResultContracts.CreateDocument("application/zip") else ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        running = scope.launch {
            val result = runCatching {
                exportChat(context, app, chat, name, withMedia, uri, onLoaded = { loaded = it }, stop = { stopEarly })
            }
            running = null
            Toast.makeText(
                context,
                result.fold({ count -> context.resources.getQuantityString(R.plurals.export_done, count, count) }, { context.getString(R.string.export_failed) }),
                Toast.LENGTH_LONG,
            ).show()
            if (result.isSuccess) onDismiss()
        }
    }

    SheetDialog(
        onDismissRequest = { if (running == null) onDismiss() },
        icon = { Icon(painterResource(R.drawable.ic_file), null) },
        title = { Text(stringResource(R.string.export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (running == null) {
                    Text(stringResource(R.string.export_intro))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { withMedia = !withMedia },
                    ) {
                        Checkbox(checked = withMedia, onCheckedChange = { withMedia = it })
                        Column {
                            Text(stringResource(R.string.export_with_media))
                            Text(
                                stringResource(R.string.export_with_media_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    Text(stringResource(if (stopEarly) R.string.export_writing else R.string.export_loading, loaded))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (running == null) {
                TextButton(onClick = {
                    stopEarly = false
                    loaded = 0
                    val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd").format(Instant.now().atZone(ZoneId.systemDefault()))
                    val base = "${safeName(name)} $stamp"
                    save.launch(if (withMedia) "$base.zip" else "$base.txt")
                }) { Text(stringResource(R.string.export_action)) }
            } else if (!stopEarly) {
                TextButton(onClick = { stopEarly = true }) { Text(stringResource(R.string.export_stop)) }
            }
        },
        dismissButton = if (running == null) {
            { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } }
        } else {
            null
        },
    )
}

/** Most backward paginations tried (a very long room stops there and saves what it has). */
private const val MAX_PAGES = 5_000

/** Writes chat [chat] to [uri]; returns how many messages were written. */
private suspend fun exportChat(
    context: Context,
    app: EstuaryApplication,
    chat: ChatRef,
    name: String,
    withMedia: Boolean,
    uri: Uri,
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
        withContext(Dispatchers.IO) {
            val output = context.contentResolver.openOutputStream(uri) ?: error("cannot write the file")
            output.use { stream ->
                if (withMedia) {
                    ZipOutputStream(stream).use { zip -> writeZip(context, app, chat, name, events, zip) }
                } else {
                    stream.write(transcript(context, name, events, attachments = emptyMap()).toByteArray())
                }
            }
        }
        return events.size
    } finally {
        timeline.destroy()
    }
}

private suspend fun writeZip(
    context: Context,
    app: EstuaryApplication,
    chat: ChatRef,
    name: String,
    events: List<TimelineEvent>,
    zip: ZipOutputStream,
) {
    val core = app.core.get()
    val attachments = HashMap<TimelineEvent, String>()
    val used = HashSet<String>()
    for (event in events) {
        val body = (event.content as? EventContent.Message)?.body as? MessageBody.Media ?: continue
        val media = body.media ?: continue
        val path = core.cachedMediaPath(chat.accountId, media.source) ?: continue
        val file = File(path)
        if (!file.isFile) continue
        val wanted = media.filename?.let(::safeName)?.takeIf { it.isNotBlank() }
            ?: "${body.kind.name.lowercase()}-${event.timestampMs}${extensionOf(media.mimetype)}"
        var entry = wanted
        var n = 1
        while (!used.add(entry)) {
            entry = wanted.substringBeforeLast('.', wanted) + " (${n++})" + wanted.substringAfterLast('.', "").let { if (it.isEmpty() || it == wanted) "" else ".$it" }
        }
        zip.putNextEntry(ZipEntry(entry))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
        attachments[event] = entry
    }
    zip.putNextEntry(ZipEntry("${safeName(name)}.txt"))
    zip.write(transcript(context, name, events, attachments).toByteArray())
    zip.closeEntry()
}

/** The chat as text: a line per message, `[date, time] Sender: text`. */
private fun transcript(context: Context, name: String, events: List<TimelineEvent>, attachments: Map<TimelineEvent, String>): String {
    val resources = context.resources
    val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
    val you = context.getString(R.string.export_you)
    return buildString {
        append(context.getString(R.string.export_header, name)).append('\n').append('\n')
        for (event in events) {
            append('[').append(time.format(Instant.ofEpochMilli(event.timestampMs.toLong()))).append("] ")
            val text = resources.eventContentText(event.content, event.isOwn)
            if (event.content is EventContent.Message) {
                append(if (event.isOwn) you else event.senderName ?: event.senderId).append(": ")
            }
            append(text.replace("\n", "\n    "))
            attachments[event]?.let { append(" <").append(context.getString(R.string.export_attached, it)).append('>') }
            append('\n')
        }
    }
}

private fun safeName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(80).ifEmpty { "chat" }

private fun extensionOf(mimetype: String?): String =
    mimetype?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }?.let { ".$it" } ?: ""
