package com.example.estuary.ui.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.estuary.R
import com.example.estuary.core.Account
import com.example.estuary.core.NetworkKind
import com.example.estuary.ui.common.NetworkBadge

/**
 * Asks who or what to chat with, and from which account: a Matrix user, room alias/ID or
 * matrix.to link, or a WhatsApp phone number.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StartChatDialog(
    state: StartChatState,
    accounts: List<Account>,
    onStart: (accountId: String, address: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf(accounts.firstOrNull()?.id) }
    val account = accounts.firstOrNull { it.id == selectedId } ?: accounts.firstOrNull()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    val network = account?.network ?: NetworkKind.MATRIX
    val start = { if (account != null) onStart(account.id, address) }

    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        title = { Text(stringResource(R.string.start_chat_title)) },
        text = {
            Column {
                if (accounts.size > 1) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        accounts.forEach { candidate ->
                            FilterChip(
                                selected = candidate.id == account?.id,
                                onClick = { selectedId = candidate.id },
                                enabled = !state.busy,
                                leadingIcon = { NetworkBadge(candidate.network, Modifier.size(18.dp)) },
                                label = {
                                    Text(candidate.userId, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = {
                        Text(
                            stringResource(
                                when (network) {
                                    NetworkKind.MATRIX -> R.string.start_chat_label
                                    NetworkKind.WHATS_APP -> R.string.start_chat_label_phone
                                },
                            ),
                        )
                    },
                    supportingText = {
                        Text(
                            stringResource(
                                when (network) {
                                    NetworkKind.MATRIX -> R.string.start_chat_hint
                                    NetworkKind.WHATS_APP -> R.string.start_chat_hint_phone
                                },
                            ),
                        )
                    },
                    singleLine = true,
                    enabled = !state.busy,
                    isError = state.error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when (network) {
                            NetworkKind.MATRIX -> KeyboardType.Email
                            NetworkKind.WHATS_APP -> KeyboardType.Phone
                        },
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { start() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                state.error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = start, enabled = !state.busy && account != null && address.isNotBlank()) {
                if (state.busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.start_chat_action))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !state.busy) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
