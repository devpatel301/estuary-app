package chat.estuary.ui.settings

import chat.estuary.ui.common.SheetDialog
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.CoreState
import chat.estuary.core.EditablePack
import chat.estuary.core.ImagePack
import chat.estuary.core.NetworkKind
import chat.estuary.core.PackImage
import chat.estuary.core.userMessage
import chat.estuary.ui.common.AppPopup
import chat.estuary.ui.create.AccountPicker
import chat.estuary.ui.timeline.PackImagePicture
import chat.estuary.ui.timeline.addPackImageFromUri
import kotlinx.coroutines.launch

/**
 * Settings › Emoji and sticker packs (Matrix): the user's own pack, to add pictures to as custom
 * emoji or stickers, rename and remove them; and the room packs they use in every chat.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PacksScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val state by app.core.state.collectAsStateWithLifecycle()
    val accounts = (state as? CoreState.Running)?.accounts.orEmpty().filter { it.network == NetworkKind.MATRIX }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val account = accounts.firstOrNull { it.id == selectedId } ?: accounts.firstOrNull()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.packs_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            if (account == null) {
                Text(
                    stringResource(R.string.packs_no_matrix),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
                return@Column
            }
            if (accounts.size > 1) {
                AccountPicker(accounts, account, onSelect = { selectedId = it.id }, modifier = Modifier.padding(vertical = 8.dp))
            }
            Text(
                stringResource(R.string.packs_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            SectionTitle(stringResource(R.string.packs_yours))
            SettingsCard { PackEditor(account.id, roomId = null, modifier = Modifier.padding(16.dp)) }
            SectionTitle(stringResource(R.string.packs_everywhere))
            SettingsCard { RoomPacksUsedEverywhere(account.id, Modifier.padding(16.dp)) }
            Spacer(Modifier.size(24.dp))
        }
    }
}

/** A room's pack (Matrix chat info): to use in every chat, and to change for those who may. */
@Composable
fun RoomPackPopup(chat: ChatRef, onDismiss: () -> Unit) {
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            Text(stringResource(R.string.packs_room), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
            PackEditor(chat.accountId, roomId = chat.id)
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) }
            }
        }
    }
}

/**
 * The pictures of a pack (the user's own, `roomId` `null`, or a room's), with adding, renaming
 * and removing where the user may; a room's has "use in every chat".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PackEditor(accountId: String, roomId: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var pack by remember(accountId, roomId) { mutableStateOf<EditablePack?>(null) }
    var error by remember(accountId, roomId) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PackImage?>(null) }
    var renaming by remember { mutableStateOf(false) }
    // What the next picked picture is added as.
    var addingEmoji by remember { mutableStateOf(true) }
    LaunchedEffect(accountId, roomId, reload) {
        try {
            pack = app.core.get().matrixImagePack(accountId, roomId)
            error = null
        } catch (e: CoreException) {
            error = e.userMessage()
        }
    }
    fun run(block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
                reload++
            } catch (e: CoreException) {
                Toast.makeText(context, e.userMessage(), Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(context, R.string.sticker_add_failed, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) run { addPackImageFromUri(app, accountId, roomId, uri, emoji = addingEmoji) }
    }
    Column(modifier) {
        val current = pack
        when {
            current == null && error == null -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp))
            }
            current == null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        current.pack.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (current.canEdit) TextButton(onClick = { renaming = true }) { Text(stringResource(R.string.packs_rename)) }
                }
                if (roomId != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.packs_use_everywhere), modifier = Modifier.weight(1f))
                        Switch(
                            checked = current.usedEverywhere,
                            enabled = !busy && current.pack.images.isNotEmpty(),
                            onCheckedChange = { on -> run { app.core.get().matrixImagePackUseEverywhere(accountId, roomId, on) } },
                        )
                    }
                }
                val images = current.pack.images
                if (images.isEmpty()) {
                    Text(
                        stringResource(if (current.canEdit) R.string.packs_empty else R.string.packs_room_none),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        images.forEach { image ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(72.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = current.canEdit) { editing = image }
                                    .padding(4.dp),
                            ) {
                                PackImagePicture(image, accountId, Modifier.size(52.dp))
                                Text(
                                    ":${image.shortcode}:",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (current.canEdit) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(true to R.string.packs_add_emoji, false to R.string.packs_add_sticker).forEach { (emoji, label) ->
                            OutlinedButton(
                                enabled = !busy,
                                onClick = {
                                    addingEmoji = emoji
                                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                },
                            ) {
                                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(label))
                            }
                        }
                    }
                }
                if (busy) Text(stringResource(R.string.packs_saving), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
    editing?.let { image ->
        PackImageDialog(
            image = image,
            accountId = accountId,
            onDismiss = { editing = null },
            onSave = { name, emoji, sticker ->
                editing = null
                run { app.core.get().matrixImagePackEdit(accountId, roomId, image.shortcode, name, emoji, sticker) }
            },
            onRemove = {
                editing = null
                run { app.core.get().matrixImagePackRemove(accountId, roomId, image.shortcode) }
            },
        )
    }
    if (renaming) {
        var name by remember { mutableStateOf(pack?.pack?.name.orEmpty()) }
        SheetDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.packs_rename)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.packs_name)) }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    renaming = false
                    run { app.core.get().matrixImagePackRename(accountId, roomId, name) }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** One picture of a pack: its shortcode, and whether it's an emoji, a sticker or both. */
@Composable
private fun PackImageDialog(
    image: PackImage,
    accountId: String,
    onDismiss: () -> Unit,
    onSave: (String, Boolean, Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    var name by remember { mutableStateOf(image.shortcode) }
    var emoji by remember { mutableStateOf(image.isEmoticon) }
    var sticker by remember { mutableStateOf(image.isSticker) }
    SheetDialog(
        onDismissRequest = onDismiss,
        icon = { PackImagePicture(image, accountId, Modifier.size(64.dp)) },
        title = { Text(":${image.shortcode}:") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.packs_shortcode)) })
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { emoji = !emoji }) {
                    Checkbox(emoji, { emoji = it })
                    Text(stringResource(R.string.packs_as_emoji))
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { sticker = !sticker }) {
                    Checkbox(sticker, { sticker = it })
                    Text(stringResource(R.string.packs_as_sticker))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && (emoji || sticker), onClick = { onSave(name, emoji, sticker) }) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onRemove) { Text(stringResource(R.string.packs_remove), color = MaterialTheme.colorScheme.error) }
        },
    )
}

/** The room packs the user uses in every chat, each to stop using. */
@Composable
private fun RoomPacksUsedEverywhere(accountId: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var packs by remember(accountId) { mutableStateOf<List<ImagePack>?>(null) }
    LaunchedEffect(accountId, reload) {
        packs = try {
            app.core.get().matrixImagePacksUsedEverywhere(accountId)
        } catch (e: CoreException) {
            Toast.makeText(context, e.userMessage(), Toast.LENGTH_LONG).show()
            emptyList()
        }
    }
    Column(modifier) {
        val list = packs
        when {
            list == null -> CircularProgressIndicator(Modifier.size(24.dp))
            list.isEmpty() -> Text(
                stringResource(R.string.packs_everywhere_none),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> list.forEach { pack ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    pack.images.firstOrNull()?.let { PackImagePicture(it, accountId, Modifier.size(36.dp)) }
                    Spacer(Modifier.width(12.dp))
                    Text(pack.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = {
                        scope.launch {
                            try {
                                app.core.get().matrixImagePackUseEverywhere(accountId, pack.id, false)
                                reload++
                            } catch (e: CoreException) {
                                Toast.makeText(context, e.userMessage(), Toast.LENGTH_LONG).show()
                            }
                        }
                    }) { Text(stringResource(R.string.packs_stop_using)) }
                }
            }
        }
    }
}
