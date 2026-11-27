package com.example.estuary.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.estuary.R
import com.example.estuary.core.Account
import com.example.estuary.core.AccountDetails
import com.example.estuary.core.ConnectionState
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.CoreState
import com.example.estuary.core.NetworkKind
import com.example.estuary.core.userMessage
import com.example.estuary.ui.common.NetworkBadge
import com.example.estuary.ui.common.coreViewModel
import com.example.estuary.ui.common.networkName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SettingsViewModel(private val holder: CoreHolder) : ViewModel() {

    val accounts: StateFlow<List<Account>> = holder.state
        .map { (it as? CoreState.Running)?.accounts.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _signingOut = MutableStateFlow<Set<String>>(emptySet())

    /** Ids of accounts with a sign-out in flight. */
    val signingOut: StateFlow<Set<String>> = _signingOut.asStateFlow()

    private val _errors = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Last sign-out error per account id. */
    val errors: StateFlow<Map<String, String>> = _errors.asStateFlow()

    /** The account disappears from [accounts] once done; without accounts the app shows onboarding. */
    fun signOut(accountId: String) {
        if (accountId in _signingOut.value) return
        _signingOut.update { it + accountId }
        _errors.update { it - accountId }
        viewModelScope.launch {
            try {
                holder.get().signOut(accountId)
            } catch (e: CoreException) {
                _errors.update { it + (accountId to e.userMessage()) }
            } finally {
                _signingOut.update { it - accountId }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onAddAccount: () -> Unit,
    onRelinkWhatsApp: (accountId: String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = coreViewModel { SettingsViewModel(it) }
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val signingOut by viewModel.signingOut.collectAsStateWithLifecycle()
    val errors by viewModel.errors.collectAsStateWithLifecycle()
    var confirmSignOut by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            accounts.forEach { account ->
                AccountSection(
                    account = account,
                    signingOut = account.id in signingOut,
                    error = errors[account.id],
                    onRelink = { onRelinkWhatsApp(account.id) },
                    onSignOut = { confirmSignOut = account.id },
                )
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.settings_add_account)) },
                leadingContent = { Icon(Icons.Default.Add, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onAddAccount),
            )

            SectionTitle(stringResource(R.string.settings_about))
            ListItem(
                headlineContent = { Text(stringResource(R.string.settings_diagnostics)) },
                supportingContent = { Text(stringResource(R.string.settings_diagnostics_summary)) },
                leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenDiagnostics),
            )
        }
    }

    val pending = confirmSignOut?.let { id -> accounts.firstOrNull { it.id == id } }
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = null },
            title = {
                Text(
                    when (pending.network) {
                        NetworkKind.MATRIX -> stringResource(R.string.settings_sign_out_title_matrix, pending.userId)
                        NetworkKind.WHATS_APP -> stringResource(R.string.settings_unlink_title_whatsapp, pending.userId)
                    },
                )
            },
            text = {
                Text(
                    when (pending.network) {
                        NetworkKind.MATRIX -> stringResource(R.string.settings_sign_out_message)
                        NetworkKind.WHATS_APP -> stringResource(R.string.settings_unlink_message)
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = null
                    viewModel.signOut(pending.id)
                }) { Text(signOutLabel(pending.network)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun AccountSection(
    account: Account,
    signingOut: Boolean,
    error: String?,
    onRelink: () -> Unit,
    onSignOut: () -> Unit,
) {
    SectionTitle(networkName(account.network))
    ListItem(
        headlineContent = { Text(account.displayName ?: account.userId) },
        supportingContent = if (account.displayName != null) {
            { Text(account.userId) }
        } else {
            null
        },
        leadingContent = {
            NetworkBadge(account.network, Modifier.size(32.dp), letterSize = 15.sp)
        },
    )
    when (val details = account.details) {
        is AccountDetails.Matrix -> {
            Row(stringResource(R.string.settings_homeserver), details.homeserverUrl)
            Row(stringResource(R.string.settings_device), details.deviceId)
        }
        is AccountDetails.WhatsApp -> {
            Row(stringResource(R.string.settings_linked_device), details.deviceId.toString())
        }
    }
    Row(stringResource(R.string.settings_connection), connectionLabel(account.connection))
    if (account.network == NetworkKind.WHATS_APP && account.connection is ConnectionState.SignedOut) {
        ListItem(
            headlineContent = {
                Text(stringResource(R.string.settings_relink), color = MaterialTheme.colorScheme.primary)
            },
            supportingContent = { Text(stringResource(R.string.settings_relink_summary)) },
            leadingContent = {
                Icon(Icons.Default.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            },
            modifier = Modifier.clickable(onClick = onRelink),
        )
    }
    ListItem(
        headlineContent = {
            Text(signOutLabel(account.network), color = MaterialTheme.colorScheme.error)
        },
        leadingContent = {
            if (signingOut) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(2.dp))
            } else {
                Icon(
                    Icons.AutoMirrored.Filled.ExitToApp,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
        supportingContent = error?.let { message -> { Text(message) } },
        modifier = Modifier.clickable(enabled = !signingOut, onClick = onSignOut),
    )
}

@Composable
private fun signOutLabel(network: NetworkKind): String = when (network) {
    NetworkKind.MATRIX -> stringResource(R.string.settings_sign_out)
    NetworkKind.WHATS_APP -> stringResource(R.string.settings_unlink)
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp),
    )
}

@Composable
private fun Row(label: String, value: String) {
    ListItem(headlineContent = { Text(label) }, supportingContent = { Text(value) })
}

@Composable
private fun connectionLabel(state: ConnectionState): String = when (state) {
    ConnectionState.Connected -> stringResource(R.string.connection_connected)
    ConnectionState.Connecting -> stringResource(R.string.connection_connecting)
    ConnectionState.Offline -> stringResource(R.string.connection_offline)
    is ConnectionState.SignedOut -> stringResource(R.string.connection_signed_out)
    is ConnectionState.Error -> stringResource(R.string.connection_error, state.message)
}
