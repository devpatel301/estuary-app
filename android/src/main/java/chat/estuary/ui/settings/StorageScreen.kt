package chat.estuary.ui.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CachedFile
import chat.estuary.core.CachedKind
import chat.estuary.core.ChatSummary
import chat.estuary.core.InboxQuery
import chat.estuary.core.StorageUsage
import chat.estuary.core.inboxFlow
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.media.forgetLoadedMedia
import chat.estuary.ui.media.formatSize
import chat.estuary.ui.timeline.Maps
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.offline.OfflineManager
import java.io.File

/**
 * Settings › Storage: what Estuary's downloads take, chat by chat (biggest first), with the
 * other caches; a chat opens its files, to see and clear them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(onBack: () -> Unit, onOpenChat: (accountId: String, chatId: String?, title: String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<StorageUsage?>(null) }
    var chats by remember { mutableStateOf<Map<String, ChatSummary>>(emptyMap()) }
    var mapBytes by remember { mutableStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    var confirmMaps by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        val core = app.core.get()
        val found = runCatching { core.storageUsage() }.getOrNull()
        val ids = found?.chats?.mapNotNull { it.chatId }?.distinct().orEmpty()
        chats = if (ids.isEmpty()) {
            emptyMap()
        } else {
            core.inboxFlow(InboxQuery(chatIds = ids), limit = Int.MAX_VALUE).first().chats
                .associateBy { key(it.chat.accountId, it.chat.id) }
        }
        mapBytes = withContext(Dispatchers.IO) { mapCacheBytes(context) }
        usage = found
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) } },
                title = { Text(stringResource(R.string.storage_title)) },
            )
        },
    ) { padding ->
        val current = usage
        if (current == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        val mediaBytes = current.chats.sumOf { it.bytes.toLong() }
        val total = mediaBytes + current.avatarBytes.toLong() + current.sendingBytes.toLong() + mapBytes
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(padding),
        ) {
            item {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                    Text(size(total), style = MaterialTheme.typography.displaySmall)
                    Text(
                        stringResource(R.string.storage_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SettingsCard {
                    StorageRow(stringResource(R.string.storage_media), stringResource(R.string.storage_media_summary), mediaBytes)
                    StorageRow(stringResource(R.string.storage_avatars), stringResource(R.string.storage_avatars_summary), current.avatarBytes.toLong())
                    StorageRow(stringResource(R.string.storage_sending), stringResource(R.string.storage_sending_summary), current.sendingBytes.toLong())
                    StorageRow(
                        stringResource(R.string.storage_maps),
                        stringResource(R.string.storage_maps_summary),
                        mapBytes,
                        onClear = if (mapBytes > 0) { { confirmMaps = true } } else null,
                    )
                }
            }
            if (current.chats.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.storage_by_chat)) }
                items(current.chats, key = { "${it.accountId}/${it.chatId}" }) { entry ->
                    val summary = entry.chatId?.let { chats[key(entry.accountId, it)] }
                    val title = when {
                        entry.chatId == null -> stringResource(R.string.storage_other_files)
                        summary != null -> summary.name
                        else -> stringResource(R.string.storage_gone_chat)
                    }
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ListItem(
                            leadingContent = {
                                if (summary != null) {
                                    InitialsAvatar(
                                        summary.name,
                                        summary.chat.id,
                                        size = 44.dp,
                                        avatarUrl = summary.avatarUrl,
                                        accountId = summary.chat.accountId,
                                    )
                                } else {
                                    Box(
                                        Modifier.size(44.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentAlignment = Alignment.Center,
                                    ) { Icon(painterResource(R.drawable.ic_image), null) }
                                }
                            },
                            headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(
                                    if (entry.chatId == null) {
                                        stringResource(R.string.storage_other_files_summary, pluralStringResource(R.plurals.storage_files, entry.files.toInt(), entry.files.toInt()))
                                    } else {
                                        pluralStringResource(R.plurals.storage_files, entry.files.toInt(), entry.files.toInt())
                                    },
                                )
                            },
                            trailingContent = { Text(size(entry.bytes.toLong()), style = MaterialTheme.typography.labelLarge) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { onOpenChat(entry.accountId, entry.chatId, title) },
                        )
                    }
                }
            }
        }
    }

    if (confirmMaps) {
        SheetDialog(
            onDismissRequest = { confirmMaps = false },
            icon = { Icon(Icons.Default.Delete, null) },
            title = { Text(stringResource(R.string.storage_maps_clear_title)) },
            text = { Text(stringResource(R.string.storage_maps_clear_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmMaps = false
                    scope.launch {
                        clearMapCache(context)
                        refresh++
                    }
                }) { Text(stringResource(R.string.storage_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmMaps = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun StorageRow(title: String, summary: String, bytes: Long, onClear: (() -> Unit)? = null) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(size(bytes), style = MaterialTheme.typography.labelLarge)
                if (onClear != null) {
                    IconButton(onClick = onClear) { Icon(Icons.Default.Delete, stringResource(R.string.storage_clear)) }
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/** What one chat's downloads are, to see and delete (some, or all). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatStorageScreen(accountId: String, chatId: String?, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<CachedFile>?>(null) }
    var kind by remember { mutableStateOf<CachedKind?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf<List<CachedFile>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        files = runCatching { app.core.get().chatCachedFiles(accountId, chatId) }.getOrDefault(emptyList())
        selected = selected.intersect(files.orEmpty().map { it.name }.toSet())
    }
    val all = files
    val shown = all?.filter { kind == null || it.kind == kind }.orEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) } },
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (all != null) {
                            Text(
                                size(all.sumOf { it.bytes.toLong() }),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        TextButton(onClick = { selected = emptySet() }) { Text(stringResource(R.string.action_cancel)) }
                    }
                },
            )
        },
        bottomBar = {
            if (!all.isNullOrEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).padding(bottom = 8.dp),
                    ) {
                        if (selected.isEmpty()) {
                            OutlinedButton(onClick = { selected = shown.map { it.name }.toSet() }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.storage_select_all))
                            }
                            Button(onClick = { confirm = shown }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(if (kind == null) R.string.storage_clear_all else R.string.storage_clear_these))
                            }
                        } else {
                            val chosen = all.filter { it.name in selected }
                            Button(onClick = { confirm = chosen }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.storage_delete_selected, chosen.size, size(chosen.sumOf { it.bytes.toLong() })))
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        if (all == null) {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        if (all.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.storage_chat_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(108.dp),
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(padding),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    val kinds = listOf(
                        null to R.string.storage_kind_all,
                        CachedKind.IMAGE to R.string.storage_kind_photos,
                        CachedKind.VIDEO to R.string.storage_kind_videos,
                        CachedKind.AUDIO to R.string.storage_kind_audio,
                        CachedKind.DOCUMENT to R.string.storage_kind_documents,
                        CachedKind.OTHER to R.string.storage_kind_other,
                    ).filter { (k, _) -> k == null || all.any { it.kind == k } }
                    kinds.forEach { (k, label) ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(label)) })
                    }
                }
            }
            items(shown, key = { it.name }) { file ->
                val isSelected = file.name in selected
                Box(
                    Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { selected = if (isSelected) selected - file.name else selected + file.name },
                ) {
                    if (file.kind == CachedKind.IMAGE) {
                        AsyncImage(model = File(file.path), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(
                            painterResource(
                                when (file.kind) {
                                    CachedKind.VIDEO -> R.drawable.ic_videocam
                                    CachedKind.AUDIO -> R.drawable.ic_mic
                                    else -> R.drawable.ic_file
                                },
                            ),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center).size(36.dp),
                        )
                    }
                    Text(
                        size(file.bytes.toLong()),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                    if (selected.isNotEmpty()) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { selected = if (it) selected + file.name else selected - file.name },
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }
                }
            }
        }
    }

    confirm?.let { doomed ->
        SheetDialog(
            onDismissRequest = { confirm = null },
            icon = { Icon(Icons.Default.Delete, null) },
            title = { Text(pluralStringResource(R.plurals.storage_delete_title, doomed.size, doomed.size, size(doomed.sumOf { it.bytes.toLong() }))) },
            text = { Text(stringResource(R.string.storage_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch {
                        val freed = runCatching { app.core.get().deleteCachedFiles(accountId, doomed.map { it.name }) }.getOrNull()
                        forgetLoadedMedia()
                        selected = emptySet()
                        if (freed != null) {
                            Toast.makeText(context, context.getString(R.string.storage_freed, size(freed.toLong())), Toast.LENGTH_SHORT).show()
                        }
                        refresh++
                    }
                }) { Text(stringResource(R.string.storage_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun key(accountId: String, chatId: String) = "$accountId/$chatId"

private fun size(bytes: Long): String = formatSize(bytes.coerceAtLeast(0).toULong()) ?: "0 B"

/** Map previews Estuary drew, and MapLibre's cache of map tiles. */
private fun mapCacheBytes(context: Context): Long {
    val previews = File(context.cacheDir, "map-previews").walkTopDown().filter { it.isFile }.sumOf { it.length() }
    val tiles = context.filesDir.listFiles { file -> file.name.startsWith("mbgl-") }.orEmpty().sumOf { it.length() }
    return previews + tiles
}

private suspend fun clearMapCache(context: Context) {
    withContext(Dispatchers.IO) { File(context.cacheDir, "map-previews").deleteRecursively() }
    Maps.init(context)
    OfflineManager.getInstance(context).clearAmbientCache(object : OfflineManager.FileSourceCallback {
        override fun onSuccess() = Unit
        override fun onError(message: String) = Unit
    })
}
