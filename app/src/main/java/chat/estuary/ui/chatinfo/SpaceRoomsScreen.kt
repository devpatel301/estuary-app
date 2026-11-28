package chat.estuary.ui.chatinfo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatChange
import chat.estuary.core.ChatKind
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.InboxQuery
import chat.estuary.core.Membership
import chat.estuary.core.NetworkKind
import chat.estuary.core.SpaceChild
import chat.estuary.core.childrenFlow
import chat.estuary.core.inboxFlow
import chat.estuary.core.spacesFlow
import chat.estuary.core.userMessage
import chat.estuary.ui.common.InitialsAvatar
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** Rounded squares for spaces, as in the Spaces tab. */
private val SpaceShape = RoundedCornerShape(percent = 28)

/**
 * The rooms (WhatsApp: groups) of a space or community. Those allowed can add rooms they're in,
 * create new ones in it, take rooms out and (Matrix) mark them as suggested.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpaceRoomsScreen(space: ChatRef, onBack: () -> Unit, onCreateRoom: () -> Unit, modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val info = chatInfoViewModel(space)
    val infoState by info.state.collectAsStateWithLifecycle()
    val canManage = infoState.details?.can?.manageRooms == true
    val whatsApp = space.network == NetworkKind.WHATS_APP
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var reload by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<SpaceChild?>(null) }

    // The space's own listing, read again after each change.
    val children by produceState<List<SpaceChild>?>(null, reload) {
        val view = try {
            app.core.get().openSpace(space)
        } catch (e: CoreException) {
            value = emptyList()
            snackbar.showSnackbar(e.userMessage())
            return@produceState
        }
        try {
            var pages = 0
            view.childrenFlow().collect { listed ->
                value = listed.children
                if (!listed.loading && !listed.complete && pages < 10) {
                    pages++
                    try {
                        view.loadMore()
                    } catch (_: CoreException) {
                    }
                }
            }
        } finally {
            view.close()
        }
    }

    fun change(change: ChatChange) {
        busy = true
        scope.launch {
            try {
                app.core.get().changeChat(space, change)
                reload++
            } catch (e: CoreException) {
                snackbar.showSnackbar(e.userMessage())
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) } },
                title = { Text(stringResource(if (whatsApp) R.string.space_groups else R.string.space_rooms)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (canManage) {
                ExtendedFloatingActionButton(
                    onClick = { adding = true },
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text(stringResource(if (whatsApp) R.string.space_add_groups else R.string.space_add_rooms)) },
                )
            }
        },
    ) { padding ->
        val list = children
        if (list == null || busy) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 96.dp), modifier = Modifier.padding(padding)) {
            if (canManage) {
                item {
                    InfoRow(Icons.Default.Add, stringResource(if (whatsApp) R.string.space_new_group else R.string.space_new_room)) { onCreateRoom() }
                }
            }
            if (list.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.space_rooms_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
            items(list, key = { it.chat.id }) { child ->
                ChildRow(
                    child = child,
                    canManage = canManage,
                    matrix = !whatsApp,
                    onSuggested = { change(ChatChange.Suggested(child.chat.id, !child.suggested)) },
                    onRemove = { removing = child },
                )
            }
        }
    }

    removing?.let { child ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.space_remove_title, child.name)) },
            text = { Text(stringResource(if (whatsApp) R.string.space_remove_body_wa else R.string.space_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    change(ChatChange.RemoveRooms(listOf(child.chat.id)))
                }) { Text(stringResource(R.string.space_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (adding) {
        AddRoomsDialog(
            space = space,
            exclude = children.orEmpty().map { it.chat.id }.toSet() + space.id,
            onDismiss = { adding = false },
            onAdd = { ids ->
                adding = false
                change(ChatChange.AddRooms(ids))
            },
        )
    }
}

@Composable
private fun ChildRow(child: SpaceChild, canManage: Boolean, matrix: Boolean, onSuggested: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        InitialsAvatar(
            child.name,
            child.chat.id,
            size = 44.dp,
            network = child.chat.network,
            shape = if (child.isSpace) SpaceShape else null,
            avatarUrl = child.avatarUrl,
            accountId = child.chat.accountId,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(child.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val details = buildList {
                if (child.memberCount > 0u) add(pluralStringResource(R.plurals.ci_members, child.memberCount.toInt(), child.memberCount.toInt()))
                if (child.membership != Membership.JOINED) add(stringResource(R.string.space_not_joined))
                if (child.suggested) add(stringResource(R.string.space_suggested))
            }
            if (details.isNotEmpty()) {
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (canManage) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.space_room_options)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (matrix) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (child.suggested) R.string.space_unsuggest else R.string.space_suggest)) },
                            onClick = {
                                menu = false
                                onSuggested()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.space_remove), color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menu = false
                            onRemove()
                        },
                    )
                }
            }
        }
    }
}

/** Pick rooms (groups) of the same account to add; Matrix spaces can take other spaces too. */
@Composable
private fun AddRoomsDialog(space: ChatRef, exclude: Set<String>, onDismiss: () -> Unit, onAdd: (List<String>) -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    var query by remember { mutableStateOf("") }
    val chosen = remember { mutableStateListOf<String>() }
    val roomsFlow = remember(query) {
        flow {
            emitAll(
                app.core.get().inboxFlow(
                    InboxQuery(accountId = space.accountId, kind = ChatKind.GROUPS, name = query.ifBlank { null }),
                    200,
                ),
            )
        }
    }
    val page by roomsFlow.collectAsStateWithLifecycle(initialValue = null)
    val spaces by produceState(emptyList<Pair<String, String>>(), query) {
        if (space.network != NetworkKind.MATRIX) return@produceState
        app.core.get().spacesFlow().collect { all ->
            value = all
                .filter { it.space.accountId == space.accountId && (query.isBlank() || it.name.contains(query, ignoreCase = true)) }
                .map { it.space.id to it.name }
        }
    }
    val options = (
        page?.chats.orEmpty().filter { it.invite == null }.map { it.chat.id to it.name } + spaces
        ).filter { it.first !in exclude }.distinctBy { it.first }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (space.network == NetworkKind.WHATS_APP) R.string.space_add_groups else R.string.space_add_rooms)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.forward_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                )
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(options, key = { it.first }) { (id, name) ->
                        val selected = id in chosen
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { if (selected) chosen.remove(id) else chosen.add(id) }
                                .padding(vertical = 4.dp),
                        ) {
                            Checkbox(checked = selected, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = chosen.isNotEmpty(), onClick = { onAdd(chosen.toList()) }) {
                Text(stringResource(R.string.space_add_n, chosen.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
