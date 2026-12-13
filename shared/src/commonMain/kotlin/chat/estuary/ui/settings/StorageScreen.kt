package chat.estuary.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.platform.toast
import chat.estuary.app.LocalApp
import org.jetbrains.compose.resources.painterResource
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.estuary.core.CachedFile
import chat.estuary.core.CachedKind
import chat.estuary.core.ChatSummary
import chat.estuary.core.InboxQuery
import chat.estuary.core.StorageUsage
import chat.estuary.core.inboxFlow
import chat.estuary.resources.*
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.media.forgetLoadedMedia
import chat.estuary.ui.media.formatSize
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Settings › Storage: what Estuary's downloads take, chat by chat (biggest first), with the
 * other caches; a chat opens its files, to see and clear them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageScreen(onBack: () -> Unit, onOpenChat: (accountId: String, chatId: String?, title: String) -> Unit) {
    val app = LocalApp.current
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
        mapBytes = app.maps.cacheBytes()
        usage = found
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
                title = { Text(stringResource(Res.string.storage_title)) },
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
                        stringResource(Res.string.storage_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                SettingsCard {
                    StorageRow(stringResource(Res.string.storage_media), stringResource(Res.string.storage_media_summary), mediaBytes)
                    StorageRow(stringResource(Res.string.storage_avatars), stringResource(Res.string.storage_avatars_summary), current.avatarBytes.toLong())
                    StorageRow(stringResource(Res.string.storage_sending), stringResource(Res.string.storage_sending_summary), current.sendingBytes.toLong())
                    StorageRow(
                        stringResource(Res.string.storage_maps),
                        stringResource(Res.string.storage_maps_summary),
                        mapBytes,
                        onClear = if (mapBytes > 0) { { confirmMaps = true } } else null,
                    )
                }
            }
            if (current.chats.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.storage_by_chat)) }
                items(current.chats, key = { "${it.accountId}/${it.chatId}" }) { entry ->
                    val summary = entry.chatId?.let { chats[key(entry.accountId, it)] }
                    val title = when {
                        entry.chatId == null -> stringResource(Res.string.storage_other_files)
                        summary != null -> summary.name
                        else -> stringResource(Res.string.storage_gone_chat)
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
                                    ) { Icon(painterResource(Res.drawable.ic_image), null) }
                                }
                            },
                            headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(
                                    if (entry.chatId == null) {
                                        stringResource(Res.string.storage_other_files_summary, pluralStringResource(Res.plurals.storage_files, entry.files.toInt(), entry.files.toInt()))
                                    } else {
                                        pluralStringResource(Res.plurals.storage_files, entry.files.toInt(), entry.files.toInt())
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
            title = { Text(stringResource(Res.string.storage_maps_clear_title)) },
            text = { Text(stringResource(Res.string.storage_maps_clear_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmMaps = false
                    scope.launch {
                        app.maps.clearCache()
                        refresh++
                    }
                }) { Text(stringResource(Res.string.storage_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmMaps = false }) { Text(stringResource(Res.string.action_cancel)) } },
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
                    IconButton(onClick = onClear) { Icon(Icons.Default.Delete, stringResource(Res.string.storage_clear)) }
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
    val platform = LocalApp.current.platform
    val app = LocalApp.current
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
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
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
                        TextButton(onClick = { selected = emptySet() }) { Text(stringResource(Res.string.action_cancel)) }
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
                                Text(stringResource(Res.string.storage_select_all))
                            }
                            Button(onClick = { confirm = shown }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(if (kind == null) Res.string.storage_clear_all else Res.string.storage_clear_these))
                            }
                        } else {
                            val chosen = all.filter { it.name in selected }
                            Button(onClick = { confirm = chosen }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(Res.string.storage_delete_selected, chosen.size, size(chosen.sumOf { it.bytes.toLong() })))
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
                Text(stringResource(Res.string.storage_chat_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        null to Res.string.storage_kind_all,
                        CachedKind.IMAGE to Res.string.storage_kind_photos,
                        CachedKind.VIDEO to Res.string.storage_kind_videos,
                        CachedKind.AUDIO to Res.string.storage_kind_audio,
                        CachedKind.DOCUMENT to Res.string.storage_kind_documents,
                        CachedKind.OTHER to Res.string.storage_kind_other,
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
                        AsyncImage(model = file.path, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Icon(
                            painterResource(
                                when (file.kind) {
                                    CachedKind.VIDEO -> Res.drawable.ic_videocam
                                    CachedKind.AUDIO -> Res.drawable.ic_mic
                                    else -> Res.drawable.ic_file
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
            title = { Text(pluralStringResource(Res.plurals.storage_delete_title, doomed.size, doomed.size, size(doomed.sumOf { it.bytes.toLong() }))) },
            text = { Text(stringResource(Res.string.storage_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch {
                        val freed = runCatching { app.core.get().deleteCachedFiles(accountId, doomed.map { it.name }) }.getOrNull()
                        forgetLoadedMedia()
                        selected = emptySet()
                        if (freed != null) {
                            platform.toast(Res.string.storage_freed, size(freed.toLong()))
                        }
                        refresh++
                    }
                }) { Text(stringResource(Res.string.storage_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
}

private fun key(accountId: String, chatId: String) = "$accountId/$chatId"

private fun size(bytes: Long): String = formatSize(bytes.coerceAtLeast(0).toULong()) ?: "0 B"
