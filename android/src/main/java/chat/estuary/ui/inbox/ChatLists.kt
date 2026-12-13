package chat.estuary.ui.inbox

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatList
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreException
import chat.estuary.core.userMessage
import chat.estuary.ui.common.AppPopup
import chat.estuary.ui.common.SheetDialog
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Chat lists, synced with the user's other devices (WhatsApp: its custom lists; Matrix: private
 * spaces only the user is in): filter chips in the Chats tab, a list's options, and putting a chat
 * in lists from its long-press options.
 */
object ChatListChanges {
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Lists changed here (made, renamed, deleted, a chat put in or out): read them again. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    fun changed() {
        _changes.tryEmit(Unit)
    }
}

/** A list in the filter row; while it's the one filtered by, its options are a tap away. */
@Composable
internal fun ListChip(list: ChatList, selected: Boolean, onClick: () -> Unit, onOptions: () -> Unit, modifier: Modifier = Modifier) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(list.name) },
        trailingIcon = if (selected) {
            {
                Icon(
                    Icons.Default.MoreVert,
                    stringResource(R.string.lists_options),
                    Modifier.size(18.dp).clickable(onClick = onOptions),
                )
            }
        } else {
            null
        },
        modifier = modifier,
    )
}

/** Rename or delete a list. */
@Composable
internal fun ListOptionsSheet(list: ChatList, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val fail = { e: CoreException -> Toast.makeText(app, e.userMessage(), Toast.LENGTH_LONG).show() }
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Text(
                list.name,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Text(
                stringResource(R.string.lists_synced),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.lists_rename)) },
                leadingContent = { Icon(Icons.Default.Edit, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { renaming = true },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.lists_delete), color = MaterialTheme.colorScheme.error) },
                leadingContent = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { deleting = true },
            )
        }
    }
    if (renaming) {
        NameListSheet(
            title = stringResource(R.string.lists_rename),
            initial = list.name,
            onDismiss = { renaming = false },
        ) { name ->
            try {
                app.core.get().renameChatList(list.accountId, list.id, name)
                ChatListChanges.changed()
                renaming = false
                onDismiss()
            } catch (e: CoreException) {
                fail(e)
            }
        }
    }
    if (deleting) {
        SheetDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.lists_delete_title, list.name)) },
            text = { Text(stringResource(R.string.lists_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        try {
                            app.core.get().deleteChatList(list.accountId, list.id)
                            ChatListChanges.changed()
                            deleting = false
                            onDismiss()
                        } catch (e: CoreException) {
                            fail(e)
                        }
                    }
                }) { Text(stringResource(R.string.lists_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

/** The "Add to list" row of a chat's long-press options. */
@Composable
internal fun AddToListOption(chat: ChatSummary) {
    if (chat.invite != null) return
    var open by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(stringResource(R.string.lists_add_to)) },
        leadingContent = { Icon(painterResource(R.drawable.ic_list), null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable { open = true },
    )
    if (open) AddToListSheet(chat.chat, onDismiss = { open = false })
}

/** Tick the lists a chat is in; or make a new one with it. */
@Composable
private fun AddToListSheet(chat: ChatRef, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var lists by remember { mutableStateOf<List<ChatList>?>(null) }
    var creating by remember { mutableStateOf(false) }
    val fail = { e: CoreException -> Toast.makeText(app, e.userMessage(), Toast.LENGTH_LONG).show() }
    LaunchedEffect(chat) {
        lists = try {
            app.core.get().chatLists().filter { it.accountId == chat.accountId }
        } catch (e: CoreException) {
            fail(e)
            emptyList()
        }
    }
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.lists_add_to),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            val shown = lists
            when {
                shown == null -> Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                }
                shown.isEmpty() -> Text(
                    stringResource(R.string.lists_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                else -> shown.forEach { list ->
                    val inIt = chat.id in list.chatIds
                    val toggle = {
                        scope.launch {
                            try {
                                app.core.get().setInChatList(chat, list.id, !inIt)
                                // At once here; the Chats tab reads them again.
                                lists = lists?.map {
                                    if (it.id != list.id) it else it.copy(chatIds = if (inIt) it.chatIds - chat.id else it.chatIds + chat.id)
                                }
                                ChatListChanges.changed()
                            } catch (e: CoreException) {
                                fail(e)
                            }
                        }
                    }
                    ListItem(
                        headlineContent = { Text(list.name) },
                        trailingContent = { Checkbox(checked = inIt, onCheckedChange = { toggle() }) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { toggle() },
                    )
                }
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.lists_new)) },
                leadingContent = { Icon(Icons.Default.Add, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable(enabled = lists != null) { creating = true },
            )
            Text(
                stringResource(R.string.lists_synced),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
    if (creating) {
        NameListSheet(
            title = stringResource(R.string.lists_new),
            initial = "",
            onDismiss = { creating = false },
        ) { name ->
            try {
                val made = app.core.get().createChatList(chat.accountId, name, listOf(chat.id))
                lists = lists.orEmpty() + made
                ChatListChanges.changed()
                creating = false
            } catch (e: CoreException) {
                fail(e)
            }
        }
    }
}

/** A list's name to type, for making or renaming it. */
@Composable
private fun NameListSheet(title: String, initial: String, onDismiss: () -> Unit, onSave: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.lists_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && name.trim() != initial && !saving,
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            onSave(name.trim())
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(stringResource(R.string.ci_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
