package chat.estuary.ui.timeline

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.RecentSticker
import chat.estuary.core.userMessage
import chat.estuary.ui.media.MediaLoad
import chat.estuary.ui.media.rememberMedia
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends one of WhatsApp's recent stickers (see [RecentStickerGrid]). */
typealias SendRecentSticker = (RecentSticker) -> Unit

/**
 * The user's favourite stickers (by account): kept on this phone, shown first in the sticker tab.
 * Long-pressing a sticker there adds or removes it.
 */
object StickerFavorites {
    private const val PREFS = "sticker_favorites"
    private val all = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private var loaded = false

    fun flow(context: Context): StateFlow<Map<String, Set<String>>> {
        load(context)
        return all.asStateFlow()
    }

    @Synchronized
    fun toggle(context: Context, accountId: String, source: String) {
        load(context)
        val mine = all.value[accountId].orEmpty()
        val now = if (source in mine) mine - source else mine + source
        all.value = all.value + (accountId to now)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putStringSet(accountId, now) }
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        all.value = prefs.all.mapNotNull { (k, v) ->
            (v as? Set<*>)?.filterIsInstance<String>()?.toSet()?.let { k to it }
        }.toMap()
    }
}

/**
 * WhatsApp: favourite stickers, then the ones sent or received recently, newest first; tapping
 * one sends it, long-pressing makes it a favourite (or not). [onMake] turns a photo into a
 * sticker and sends it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RecentStickerGrid(
    accountId: String,
    onSend: SendRecentSticker,
    onMake: ((Uri) -> Unit)? = null,
    /** Sends a sticker of an added pack; `null`: packs aren't shown. */
    onSendFile: ((java.io.File) -> Unit)? = null,
) {
    val context = LocalContext.current
    val packs by StickerPacks.flow(context).collectAsStateWithLifecycle()
    val mine = packs.filter { it.accountId == accountId }
    // The pack shown (its id); `null`: the recent ones.
    var shown by remember(accountId) { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<InstalledPack?>(null) }
    var addingLink by remember { mutableStateOf(false) }
    val pack = mine.firstOrNull { it.id == shown }
    Column(Modifier.fillMaxSize()) {
        if (onSendFile != null) {
            androidx.compose.foundation.lazy.LazyRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                item(key = "recent") {
                    PackTab(selected = pack == null, label = stringResource(R.string.stickers_recent), onClick = { shown = null }) {
                        Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_history), null)
                    }
                }
                items(mine.size, key = { mine[it].id }) { i ->
                    val p = mine[i]
                    PackTab(
                        selected = pack?.id == p.id,
                        label = p.name,
                        onClick = { shown = p.id },
                        onLongClick = { removing = p },
                    ) {
                        (p.tray ?: p.stickers.firstOrNull())?.let { PackSticker(it, Modifier.fillMaxSize()) }
                    }
                }
                // Adding a pack by its link (wa.me/stickerpack/…).
                item(key = "add") {
                    PackTab(selected = false, label = stringResource(R.string.sticker_pack_add_link), onClick = { addingLink = true }) {
                        Icon(androidx.compose.material.icons.Icons.Default.Add, stringResource(R.string.sticker_pack_add_link))
                    }
                }
            }
        }
        Box(Modifier.weight(1f)) {
            if (pack != null && onSendFile != null) {
                LazyVerticalGrid(columns = GridCells.Adaptive(80.dp), contentPadding = PaddingValues(8.dp), modifier = Modifier.fillMaxSize()) {
                    items(pack.stickers, key = { it.name }) { file ->
                        PackSticker(
                            file,
                            Modifier
                                .padding(4.dp)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClickLabel = stringResource(R.string.media_sticker)) { onSendFile(file) },
                        )
                    }
                }
            } else {
                RecentGrid(accountId, onSend, onMake)
            }
        }
    }
    if (addingLink) AddStickerPackSheet(accountId, link = null, onDismiss = { addingLink = false })
    removing?.let { doomed ->
        chat.estuary.ui.common.SheetDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.sticker_pack_remove_title, doomed.name)) },
            text = { Text(stringResource(R.string.sticker_pack_remove_text)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    removing = null
                    if (shown == doomed.id) shown = null
                    StickerPacks.remove(doomed)
                }) { Text(stringResource(R.string.sticker_pack_remove)) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** A tab of the sticker panel: the recent stickers, or a pack (long-press to remove it). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PackTab(selected: Boolean, label: String, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, icon: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onClickLabel = label)
            .padding(6.dp),
    ) { icon() }
}

/** The recent and favourite stickers, and making one of a photo. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentGrid(accountId: String, onSend: SendRecentSticker, onMake: ((Uri) -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val favorites by StickerFavorites.flow(context).collectAsStateWithLifecycle()
    val mine = favorites[accountId].orEmpty()
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onMake?.invoke(uri)
    }
    var stickers by remember(accountId) { mutableStateOf<List<RecentSticker>?>(null) }
    var failed by remember(accountId) { mutableStateOf<String?>(null) }
    LaunchedEffect(accountId) {
        stickers = try {
            app.core.get().recentStickers(accountId)
        } catch (e: CoreException) {
            failed = e.userMessage()
            emptyList()
        }
    }
    // Favourites first, then the rest as they were.
    val list = stickers?.sortedByDescending { it.source in mine }
    when {
        list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        list.isEmpty() && onMake == null -> Text(
            failed ?: stringResource(R.string.stickers_recent_none),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(24.dp),
        )
        else -> LazyVerticalGrid(
            columns = GridCells.Adaptive(80.dp),
            contentPadding = PaddingValues(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (onMake != null) {
                item(key = "make") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .padding(4.dp)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable {
                                pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                    ) {
                        Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.sticker_make),
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                    }
                }
            }
            if (list.isEmpty()) {
                item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        failed ?: stringResource(R.string.stickers_recent_none),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(list, key = { it.source }) { sticker ->
                val handle = rememberMedia(accountId, sticker.source)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(4.dp)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            onClick = { onSend(sticker) },
                            onLongClick = {
                                val adding = sticker.source !in mine
                                StickerFavorites.toggle(context, accountId, sticker.source)
                                Toast.makeText(
                                    context,
                                    if (adding) R.string.sticker_favorite_added else R.string.sticker_favorite_removed,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        ),
                ) {
                    val file = handle?.file
                    when {
                        file != null -> AsyncImage(
                            model = file,
                            contentDescription = stringResource(R.string.media_sticker),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                        handle?.state is MediaLoad.Failed -> Icon(
                            painterResource(R.drawable.ic_sticker),
                            contentDescription = stringResource(R.string.media_sticker),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                    if (sticker.source in mine) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = stringResource(R.string.sticker_favorite),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.align(Alignment.TopEnd).size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Sends [sticker] to the WhatsApp chat [chat] in the app's scope (so it carries on if the chat
 * closes). Problems show as a toast.
 */
fun sendRecentSticker(app: EstuaryApplication, chat: ChatRef, sticker: RecentSticker, replyTo: String?) {
    app.appScope.launch {
        try {
            app.core.get().sendRecentSticker(chat, sticker.source, replyTo)
        } catch (e: CoreException) {
            withContext(Dispatchers.Main) {
                Toast.makeText(app, e.userMessage().ifBlank { app.getString(R.string.sticker_send_failed) }, Toast.LENGTH_LONG).show()
            }
        }
    }
}
