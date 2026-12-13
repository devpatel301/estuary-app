package chat.estuary.ui.create

import androidx.compose.runtime.getValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.core.Account
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.DirectoryRoom
import chat.estuary.core.NetworkKind
import chat.estuary.core.userMessage
import chat.estuary.resources.*
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.LoadMoreEffect
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.inbox.EmptyState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

data class DirectoryState(
    val accountId: String? = null,
    val term: String = "",
    val server: String = "",
    val rooms: List<DirectoryRoom> = emptyList(),
    val nextBatch: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val joining: Set<String> = emptySet(),
)

/** A joined directory room: a chat to open, or a space. */
sealed interface DirectoryJoin {
    data class Chat(val chat: ChatSummary) : DirectoryJoin
    data class Space(val space: ChatRef, val name: String) : DirectoryJoin
}

@OptIn(FlowPreview::class)
class RoomDirectoryViewModel(private val holder: CoreHolder) : ViewModel() {
    val accounts: StateFlow<List<Account>> = holder.state
        .map { state -> (state as? CoreState.Running)?.accounts.orEmpty().filter { it.network == NetworkKind.MATRIX } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _state = MutableStateFlow(DirectoryState())
    val state: StateFlow<DirectoryState> = _state.asStateFlow()

    private val _joined = Channel<DirectoryJoin>(Channel.BUFFERED)
    val joined: Flow<DirectoryJoin> = _joined.receiveAsFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var search: Job? = null

    fun setAccount(id: String) {
        _state.update { it.copy(accountId = id) }
        refresh(immediately = true)
    }

    fun setTerm(term: String) {
        _state.update { it.copy(term = term) }
        refresh()
    }

    fun setServer(server: String) {
        _state.update { it.copy(server = server) }
        refresh()
    }

    /** Searches again from the first page (debounced while typing). */
    fun refresh(immediately: Boolean = false) {
        search?.cancel()
        search = viewModelScope.launch {
            if (!immediately) delay(400)
            load(since = null)
        }
    }

    fun loadMore() {
        val current = _state.value
        val next = current.nextBatch ?: return
        if (current.loading) return
        search = viewModelScope.launch { load(since = next) }
    }

    private suspend fun load(since: String?) {
        val current = _state.value
        val account = current.accountId ?: accounts.value.firstOrNull()?.id ?: return
        _state.update { it.copy(loading = true, error = null, accountId = account) }
        try {
            val page = holder.get().searchRoomDirectory(
                account,
                current.term.takeIf { it.isNotBlank() },
                current.server.takeIf { it.isNotBlank() },
                since,
            )
            _state.update {
                it.copy(
                    rooms = if (since == null) page.rooms else it.rooms + page.rooms,
                    nextBatch = page.nextBatch,
                    loading = false,
                )
            }
        } catch (e: CoreException) {
            _state.update { it.copy(loading = false, error = e.userMessage(), rooms = if (since == null) emptyList() else it.rooms) }
        }
    }

    fun join(room: DirectoryRoom) {
        val account = _state.value.accountId ?: return
        if (room.id in _state.value.joining) return
        _state.update { it.copy(joining = it.joining + room.id) }
        viewModelScope.launch {
            try {
                // Through the server that listed it, which can get us in. One the user is in
                // already opens by its id, without asking the server.
                val target = if (room.isJoined) room.id else room.alias ?: room.id
                val chat = holder.get().startChat(account, "https://matrix.to/#/$target?via=${room.server}")
                _joined.send(
                    if (room.isSpace) {
                        DirectoryJoin.Space(chat.chat, room.name ?: chat.name)
                    } else {
                        DirectoryJoin.Chat(chat)
                    },
                )
            } catch (e: CoreException) {
                _messages.send(e.userMessage())
            } finally {
                _state.update { it.copy(joining = it.joining - room.id) }
            }
        }
    }
}

/** Public rooms of a Matrix server's directory, searchable, with Join. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomDirectoryScreen(
    onBack: () -> Unit,
    onOpenChat: (ChatSummary) -> Unit,
    onOpenSpace: (ChatRef, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = coreViewModel { RoomDirectoryViewModel(it) }
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(accounts.isNotEmpty()) { if (accounts.isNotEmpty()) viewModel.refresh(immediately = true) }
    LaunchedEffect(viewModel) {
        viewModel.joined.collect {
            when (it) {
                is DirectoryJoin.Chat -> onOpenChat(it.chat)
                is DirectoryJoin.Space -> onOpenSpace(it.space, it.name)
            }
        }
    }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    val account = accounts.firstOrNull { it.id == state.accountId } ?: accounts.firstOrNull()

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.directory_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (accounts.isEmpty()) {
                EmptyState(title = stringResource(Res.string.directory_no_matrix))
                return@Column
            }
            if (accounts.size > 1) {
                AccountPicker(accounts, account, onSelect = { viewModel.setAccount(it.id) })
            }
            PillSearchField(
                value = state.term,
                onValueChange = viewModel::setTerm,
                placeholder = stringResource(Res.string.directory_search),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            OutlinedTextField(
                value = state.server,
                onValueChange = viewModel::setServer,
                label = { Text(stringResource(Res.string.directory_server)) },
                placeholder = { Text(account?.userId?.substringAfter(':').orEmpty()) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.refresh(immediately = true) }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            val listState = rememberLazyListState()
            LoadMoreEffect(
                listState,
                enabled = state.nextBatch != null && !state.loading,
                itemCount = state.rooms.size,
                onLoadMore = viewModel::loadMore,
            )
            LazyColumn(state = listState, contentPadding = PaddingValues(vertical = 8.dp), modifier = Modifier.fillMaxSize()) {
                items(state.rooms, key = { it.id }) { room ->
                    DirectoryRow(room, joining = room.id in state.joining, onJoin = { viewModel.join(room) })
                }
                item { // Unkeyed: a keyed footer would hold the scroll position as items load above it.
                    val error = state.error
                    when {
                        state.loading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                        error != null -> Text(
                            error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(20.dp),
                        )
                        state.rooms.isEmpty() -> Text(
                            stringResource(Res.string.directory_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectoryRow(room: DirectoryRoom, joining: Boolean, onJoin: () -> Unit) {
    val name = room.name ?: room.alias ?: room.id
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onJoin)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        InitialsAvatar(name, room.id, size = 44.dp, shape = if (room.isSpace) RoundedCornerShape(percent = 28) else null)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    room.topic?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() },
                    pluralStringResource(Res.plurals.space_members, room.memberCount.toInt(), room.memberCount.toInt()),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (joining) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            if (room.isJoined) {
                OutlinedButton(onClick = onJoin) { Text(stringResource(Res.string.directory_open)) }
            } else {
                FilledTonalButton(onClick = onJoin) { Text(stringResource(Res.string.space_join)) }
            }
        }
    }
}
