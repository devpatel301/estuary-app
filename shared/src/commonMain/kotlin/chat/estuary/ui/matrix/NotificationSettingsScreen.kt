package chat.estuary.ui.matrix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.DefaultNotificationMode
import chat.estuary.core.MatrixNotificationSettings
import chat.estuary.core.userMessage
import chat.estuary.ui.chatinfo.Card
import chat.estuary.ui.chatinfo.ChoiceDialog
import chat.estuary.ui.chatinfo.InfoRow
import chat.estuary.ui.chatinfo.SwitchRow
import chat.estuary.ui.common.coreViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

data class NotificationSettingsState(
    /** `null` while loading. */
    val settings: MatrixNotificationSettings? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

/** The notification settings (push rules) of Matrix account [accountId]. */
class NotificationSettingsViewModel(private val holder: CoreHolder, private val accountId: String) : ViewModel() {
    private val _state = MutableStateFlow(NotificationSettingsState())
    val state: StateFlow<NotificationSettingsState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    init {
        reload()
    }

    private fun reload() {
        viewModelScope.launch {
            try {
                val settings = holder.get().matrixNotificationSettings(accountId)
                _state.update { it.copy(settings = settings, error = null) }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    /** Shows [optimistic] at once, runs [block], then reads the settings back. */
    private fun change(optimistic: (MatrixNotificationSettings) -> MatrixNotificationSettings, block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { s -> s.copy(busy = true, settings = s.settings?.let(optimistic)) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: CoreException) {
                _messages.send(e.userMessage())
            } finally {
                _state.update { it.copy(busy = false) }
                reload()
            }
        }
    }

    fun setEnabled(enabled: Boolean) = change({ it.copy(enabled = enabled) }) {
        holder.get().matrixSetNotificationsEnabled(accountId, enabled)
    }

    fun setDefault(oneToOne: Boolean, mode: DefaultNotificationMode) =
        change({ if (oneToOne) it.copy(oneToOne = mode) else it.copy(group = mode) }) {
            holder.get().matrixSetDefaultNotificationMode(accountId, oneToOne, mode)
        }

    fun setRoomMentions(enabled: Boolean) = change({ it.copy(roomMentions = enabled) }) {
        holder.get().matrixSetRoomMentionNotifications(accountId, enabled)
    }

    fun addKeyword(keyword: String) = change({ it.copy(keywords = (it.keywords + keyword.trim()).distinct()) }) {
        holder.get().matrixAddNotificationKeyword(accountId, keyword)
    }

    fun removeKeyword(keyword: String) = change({ it.copy(keywords = it.keywords - keyword) }) {
        holder.get().matrixRemoveNotificationKeyword(accountId, keyword)
    }
}

/**
 * A Matrix account's notification settings, kept on the server for all the user's Matrix apps:
 * on or off, the defaults for one-to-one and group chats, @room mentions and keywords.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSettingsScreen(accountId: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val viewModel = coreViewModel(key = "notifications:$accountId") { NotificationSettingsViewModel(it, accountId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    var choosing by remember { mutableStateOf<Boolean?>(null) }
    var adding by remember { mutableStateOf(false) }
    val settings = state.settings

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.matrix_notif_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (settings == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                val error = state.error
                if (error != null) Text(error, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp)) else CircularProgressIndicator()
            }
            return@Scaffold
        }
        val on = settings.enabled
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.padding(padding)) {
            item {
                Text(
                    stringResource(Res.string.matrix_notif_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
            }
            item {
                Card(null) {
                    SwitchRow(
                        stringResource(Res.string.matrix_notif_enabled),
                        stringResource(Res.string.matrix_notif_enabled_summary),
                        checked = on,
                        enabled = !state.busy,
                        onChange = viewModel::setEnabled,
                    )
                }
            }
            item {
                Card(stringResource(Res.string.matrix_notif_section_defaults)) {
                    InfoRow(
                        Icons.Default.Person,
                        stringResource(Res.string.matrix_notif_one_to_one),
                        modeLabel(settings.oneToOne),
                        enabled = on && !state.busy,
                    ) { choosing = true }
                    InfoRow(
                        painterIcon = Res.drawable.ic_tab_chats,
                        title = stringResource(Res.string.matrix_notif_groups),
                        subtitle = modeLabel(settings.group),
                        enabled = on && !state.busy,
                    ) { choosing = false }
                    Text(
                        stringResource(Res.string.matrix_notif_defaults_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    )
                }
            }
            item {
                Card(stringResource(Res.string.matrix_notif_section_mentions)) {
                    SwitchRow(
                        stringResource(Res.string.matrix_notif_room),
                        stringResource(Res.string.matrix_notif_room_summary),
                        checked = settings.roomMentions,
                        enabled = on && !state.busy,
                        onChange = viewModel::setRoomMentions,
                    )
                }
            }
            item {
                Card(stringResource(Res.string.matrix_notif_section_keywords)) {
                    Text(
                        stringResource(if (settings.keywords.isEmpty()) Res.string.matrix_notif_no_keywords else Res.string.matrix_notif_keywords_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    )
                    settings.keywords.forEach { keyword ->
                        ListItem(
                            headlineContent = { Text(keyword) },
                            trailingContent = {
                                IconButton(onClick = { viewModel.removeKeyword(keyword) }, enabled = !state.busy) {
                                    Icon(Icons.Default.Close, stringResource(Res.string.matrix_notif_remove_keyword, keyword))
                                }
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                    InfoRow(Icons.Default.Add, stringResource(Res.string.matrix_notif_add_keyword), enabled = !state.busy) { adding = true }
                }
            }
        }
    }

    choosing?.let { oneToOne ->
        val current = if (oneToOne) settings?.oneToOne else settings?.group
        val modes = listOf(DefaultNotificationMode.ALL_MESSAGES, DefaultNotificationMode.MENTIONS_AND_KEYWORDS)
        ChoiceDialog(
            title = stringResource(if (oneToOne) Res.string.matrix_notif_one_to_one else Res.string.matrix_notif_groups),
            options = modes.map { modeLabel(it) },
            selected = current?.let { modes.indexOf(it) } ?: -1,
            onDismiss = { choosing = null },
        ) { i ->
            choosing = null
            viewModel.setDefault(oneToOne, modes[i])
        }
    }
    if (adding) {
        KeywordDialog(onDismiss = { adding = false }) { keyword ->
            adding = false
            viewModel.addKeyword(keyword)
        }
    }
}

@Composable
private fun modeLabel(mode: DefaultNotificationMode?): String = stringResource(
    when (mode) {
        DefaultNotificationMode.ALL_MESSAGES -> Res.string.matrix_notif_mode_all
        DefaultNotificationMode.MENTIONS_AND_KEYWORDS -> Res.string.matrix_notif_mode_mentions
        null -> Res.string.matrix_notif_mixed
    },
)

@Composable
private fun KeywordDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var keyword by remember { mutableStateOf("") }
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.matrix_notif_add_keyword)) },
        text = {
            OutlinedTextField(
                value = keyword,
                onValueChange = { keyword = it },
                label = { Text(stringResource(Res.string.matrix_notif_keyword)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (keyword.isNotBlank()) onAdd(keyword.trim()) }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onAdd(keyword.trim()) }, enabled = keyword.isNotBlank()) {
                Text(stringResource(Res.string.matrix_notif_add))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}
