package chat.estuary.ui.create

import androidx.compose.runtime.getValue
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.core.Account
import chat.estuary.core.ChatSummary
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.ChatKind
import chat.estuary.core.InboxQuery
import chat.estuary.core.NetworkKind
import chat.estuary.core.PersonResult
import chat.estuary.core.inboxFlow
import chat.estuary.core.userMessage
import chat.estuary.resources.*
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.common.networkName
import chat.estuary.ui.inbox.ChatRow
import chat.estuary.ui.inbox.SectionHeader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import chat.estuary.ui.common.NetworkBadge
import org.jetbrains.compose.resources.stringResource

/** People found for the current query; [loading] while the directories are being asked. */
data class PeopleResults(val query: String = "", val people: List<PersonResult> = emptyList(), val loading: Boolean = false)

/** A chat to start with exactly what was typed, on one account. */
data class DirectAddress(val account: Account, val address: String)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class NewChatViewModel(private val holder: CoreHolder) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val settled = _query.map { it.trim() }.debounce(300).distinctUntilChanged()

    val accounts: StateFlow<List<Account>> = holder.state
        .map { (it as? CoreState.Running)?.accounts.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Existing direct chats whose name matches. */
    val chats: StateFlow<List<ChatSummary>> = settled
        .flatMapLatest { q ->
            if (q.isEmpty()) {
                flowOf(emptyList())
            } else {
                flow { emitAll(holder.get().inboxFlow(InboxQuery(name = q, kind = ChatKind.PEOPLE), 8).map { it.chats }) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _people = MutableStateFlow(PeopleResults())
    val people: StateFlow<PeopleResults> = _people.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _opened = Channel<ChatSummary>(Channel.BUFFERED)
    val opened: Flow<ChatSummary> = _opened.receiveAsFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            settled.collect { q ->
                if (q.length < 2) {
                    _people.value = PeopleResults(q)
                    return@collect
                }
                _people.value = PeopleResults(q, _people.value.people, loading = true)
                _people.value = try {
                    PeopleResults(q, holder.get().searchPeople(q))
                } catch (e: CoreException) {
                    PeopleResults(q)
                }
            }
        }
    }

    fun setQuery(value: String) {
        _query.value = value
    }

    private companion object {
        val WHATSAPP_USERNAME = Regex("^@[A-Za-z0-9._]*[A-Za-z][A-Za-z0-9._]*(\\s+\\d+)?$")
    }

    /** Accounts on which what was typed can be used as an address directly. */
    fun directAddresses(query: String, accounts: List<Account>): List<DirectAddress> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val matrix = q.startsWith("@") || q.startsWith("#") || q.startsWith("!") || q.contains("matrix.to/") || q.startsWith("matrix:")
        val phone = q.count { it.isDigit() } >= 7 && q.all { it.isDigit() || it in "+-() ." } || q.contains("wa.me/") || q.contains("chat.whatsapp.com/")
        // A WhatsApp username: @handle, maybe with its username key after it ("@some.one 1234").
        val username = WHATSAPP_USERNAME.matches(q)
        return accounts.filter {
            (matrix && it.network == NetworkKind.MATRIX && !(username && ':' !in q)) ||
                ((phone || username) && it.network == NetworkKind.WHATS_APP)
        }.map { DirectAddress(it, q) }
    }

    fun start(accountId: String, address: String) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                _opened.send(holder.get().startChat(accountId, address))
            } catch (e: CoreException) {
                _messages.send(e.userMessage())
            } finally {
                _busy.update { false }
            }
        }
    }
}

/**
 * Start a chat: type a name to find people in Matrix user directories and WhatsApp contacts, or a
 * Matrix ID / room address / phone number to use it directly.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatScreen(onBack: () -> Unit, onOpenChat: (ChatSummary) -> Unit, modifier: Modifier = Modifier) {
    val viewModel = coreViewModel { NewChatViewModel(it) }
    val query by viewModel.query.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val chats by viewModel.chats.collectAsStateWithLifecycle()
    val people by viewModel.people.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(viewModel) { viewModel.opened.collect(onOpenChat) }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.new_chat)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back))
                    }
                },
                actions = {
                    if (busy) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 2.dp)
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            PillSearchField(
                value = query,
                onValueChange = viewModel::setQuery,
                placeholder = stringResource(Res.string.new_chat_search_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Search),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .focusRequester(focus),
            )
            val direct = viewModel.directAddresses(query, accounts)
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                if (query.isBlank()) {
                    item(key = "hint") {
                        Text(
                            stringResource(Res.string.new_chat_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                        )
                    }
                }
                items(direct, key = { "direct:${it.account.id}" }) { target ->
                    ActionRow(
                        title = stringResource(Res.string.new_chat_with, target.address),
                        subtitle = accountLabel(target.account, accounts.size > 1),
                        network = target.account.network,
                        onClick = { viewModel.start(target.account.id, target.address) },
                    )
                }
                if (chats.isNotEmpty()) {
                    item(key = "header:chats") { SectionHeader(stringResource(Res.string.new_chat_existing)) }
                    items(chats, key = { "chat:${it.chat.accountId}:${it.chat.id}" }) { chat ->
                        ChatRow(chat, selected = false, onClick = { onOpenChat(chat) })
                    }
                }
                if (people.people.isNotEmpty() || people.loading) {
                    item(key = "header:people") { SectionHeader(stringResource(Res.string.new_chat_people)) }
                }
                items(people.people, key = { "person:${it.accountId}:${it.address}" }) { person ->
                    val account = accounts.firstOrNull { it.id == person.accountId }
                    PersonRow(
                        person = person,
                        subtitle = listOfNotNull(
                            person.address.takeIf { person.displayName != null },
                            account?.let { accountLabel(it, accounts.size > 1) },
                        ).joinToString(" · "),
                        onClick = { viewModel.start(person.accountId, person.address) },
                    )
                }
                if (people.loading) {
                    item(key = "loading") {
                        CircularProgressIndicator(Modifier.padding(24.dp).size(24.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonRow(person: PersonResult, subtitle: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        InitialsAvatar(person.displayName ?: person.address, person.address, size = 44.dp, network = person.network)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                person.displayName ?: person.address,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A row that does something with what was typed, e.g. "Message @alice:example.org". */
@Composable
fun ActionRow(title: String, subtitle: String?, network: NetworkKind, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        NetworkBadge(network, Modifier.size(32.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

/** "via Matrix" or, with several accounts, "via @alice:example.org". */
@Composable
fun accountLabel(account: Account, showAddress: Boolean): String =
    stringResource(Res.string.via_account, if (showAddress) account.userId else networkName(account.network))
