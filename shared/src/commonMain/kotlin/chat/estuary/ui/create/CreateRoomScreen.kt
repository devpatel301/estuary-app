package chat.estuary.ui.create

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import chat.estuary.resources.*
import chat.estuary.ui.chatinfo.PeoplePicker
import chat.estuary.core.PersonResult
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.core.Account
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.NetworkKind
import chat.estuary.core.NewRoom
import chat.estuary.core.userMessage
import chat.estuary.ui.common.coreViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import chat.estuary.core.ChatRef
import org.jetbrains.compose.resources.stringResource

data class CreateRoomState(val busy: Boolean = false, val error: String? = null)

class CreateRoomViewModel(private val holder: CoreHolder) : ViewModel() {
    val accounts: StateFlow<List<Account>> = holder.state
        .map { (it as? CoreState.Running)?.accounts.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _state = MutableStateFlow(CreateRoomState())
    val state: StateFlow<CreateRoomState> = _state.asStateFlow()

    private val _created = Channel<ChatSummary>(Channel.BUFFERED)
    val created: Flow<ChatSummary> = _created.receiveAsFlow()

    fun create(accountId: String, room: NewRoom) {
        if (_state.value.busy) return
        _state.value = CreateRoomState(busy = true)
        viewModelScope.launch {
            try {
                _created.send(holder.get().createRoom(accountId, room))
                _state.value = CreateRoomState()
            } catch (e: CoreException) {
                _state.value = CreateRoomState(error = e.userMessage())
            }
        }
    }
}

/**
 * Create a room or a space (Matrix), or a group or a community (WhatsApp), on one of the
 * accounts. [onCreated] gets the new chat (for a space or community, the space to open).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateRoomScreen(
    isSpace: Boolean,
    onBack: () -> Unit,
    onCreated: (ChatSummary) -> Unit,
    modifier: Modifier = Modifier,
    /** Create it in this space (community), on its account. */
    parent: ChatRef? = null,
) {
    val viewModel = coreViewModel(key = "create:$isSpace:${parent?.id.orEmpty()}") { CreateRoomViewModel(it) }
    val allAccounts by viewModel.accounts.collectAsStateWithLifecycle()
    val accounts = if (parent == null) allAccounts else allAccounts.filter { it.id == parent.accountId }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.created.collect(onCreated) }

    var accountId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var topic by rememberSaveable { mutableStateOf("") }
    var isPublic by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    val invite = remember { mutableStateListOf<PersonResult>() }
    val account = accounts.firstOrNull { it.id == accountId } ?: accounts.firstOrNull()
    val matrix = account?.network == NetworkKind.MATRIX

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                isSpace && !matrix -> Res.string.create_community
                                isSpace -> Res.string.create_space
                                !matrix -> Res.string.create_group
                                else -> Res.string.create_room
                            },
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
        ) {
            if (accounts.size > 1) {
                AccountPicker(accounts, account, onSelect = { accountId = it.id })
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(horizontal = 16.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(Res.string.create_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (matrix) {
                    OutlinedTextField(
                        value = topic,
                        onValueChange = { topic = it },
                        label = { Text(stringResource(Res.string.create_topic)) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(Res.string.create_public), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(if (isPublic) Res.string.create_public_on else Res.string.create_public_off),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = isPublic, onCheckedChange = { isPublic = it })
                    }
                    if (isPublic) {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it.replace(" ", "-").lowercase() },
                            label = { Text(stringResource(Res.string.create_address)) },
                            prefix = { Text("#") },
                            suffix = { Text(":" + account.userId.substringAfter(':')) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (!(isSpace && !matrix) && account != null) {
                    Text(stringResource(Res.string.create_invite), style = MaterialTheme.typography.titleSmall)
                    // Picking people as in a chat's "Add people" (search, chips), not typing a list.
                    PeoplePicker(
                        accountId = account.id,
                        network = account.network,
                        picked = invite,
                    )
                }
                state.error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                Button(
                    enabled = account != null && name.isNotBlank() && !state.busy,
                    onClick = {
                        val target = account ?: return@Button
                        viewModel.create(
                            target.id,
                            NewRoom(
                                name = name.trim(),
                                topic = topic.trim().takeIf { matrix && it.isNotEmpty() },
                                isPublic = matrix && isPublic,
                                address = address.trim().takeIf { matrix && isPublic && it.isNotEmpty() },
                                isSpace = isSpace,
                                invite = invite.map { it.address },
                                parent = parent?.id,
                            ),
                        )
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    if (state.busy) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(Res.string.create_action))
                    }
                }
            }
        }
    }
}
