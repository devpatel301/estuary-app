package com.example.estuary.ui.security

import com.example.estuary.core.IdentityResetAuth
import com.example.estuary.core.IdentityReset
import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.DeviceVerification
import com.example.estuary.core.MatrixSecurity
import com.example.estuary.core.MatrixVerification
import com.example.estuary.core.NetworkKind
import com.example.estuary.core.RecoveryStatus
import com.example.estuary.core.SecurityState
import com.example.estuary.core.VerificationEmoji
import com.example.estuary.core.VerificationPhase
import com.example.estuary.core.phaseFlow
import com.example.estuary.core.stateFlow
import com.example.estuary.core.userMessage
import com.example.estuary.ui.common.AuthScaffold
import com.example.estuary.ui.common.coreViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SecurityUiState(
    /** `null` while loading. */
    val security: SecurityState? = null,
    val busy: Boolean = false,
    val error: String? = null,
    /** A recovery key just created: show it once. */
    val newRecoveryKey: String? = null,
    /** An emoji verification in progress and where it is. */
    val phase: VerificationPhase? = null,
    /** An identity reset waiting for the password or a browser approval. */
    val resetAuth: IdentityResetAuth? = null,
)

class SecurityViewModel(
    holder: CoreHolder,
    accountId: String,
    private val app: EstuaryApplication,
) : ViewModel() {

    private val security = viewModelScope.async { holder.get().matrixSecurity(accountId) }
    private var verification: MatrixVerification? = null
    private var verificationJob: Job? = null

    private val _state = MutableStateFlow(SecurityUiState())
    val state: StateFlow<SecurityUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                security.await().stateFlow().collect { s -> _state.update { it.copy(security = s) } }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
        // A request from another session that the user opened this screen for.
        app.pendingVerification.value?.takeIf { it.first == accountId }?.let { (_, incoming) ->
            app.pendingVerification.value = null
            follow(incoming)
        }
    }

    private fun follow(v: MatrixVerification) {
        verificationJob?.cancel()
        verification?.close()
        verification = v
        verificationJob = viewModelScope.launch {
            v.phaseFlow().collect { phase -> _state.update { it.copy(phase = phase) } }
        }
    }

    private fun run(action: suspend (MatrixSecurity) -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                action(security.await())
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun recover(key: String) = run { it.recover(key) }

    fun enableRecovery() = run { s -> s.enableRecovery().also { key -> _state.update { it.copy(newRecoveryKey = key) } } }

    fun resetRecoveryKey() = run { s -> s.resetRecoveryKey().also { key -> _state.update { it.copy(newRecoveryKey = key) } } }

    fun keySaved() = _state.update { it.copy(newRecoveryKey = null) }

    fun verifyWithOtherDevice() = run { follow(it.verifyWithOtherDevice()) }

    private var reset: IdentityReset? = null

    /** Starts replacing the identity (after the user confirmed the warning). */
    fun startReset() = run { s ->
        val started = s.resetIdentity()
        val auth = started.auth()
        if (auth is IdentityResetAuth.Done) {
            started.close()
        } else {
            reset = started
            _state.update { it.copy(resetAuth = auth) }
        }
    }

    /** Finishes the reset with the password, or after the browser approval. */
    fun confirmReset(password: String?) {
        val r = reset ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                r.confirm(password)
                r.close()
                reset = null
                _state.update { it.copy(resetAuth = null) }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun cancelReset() {
        val r = reset ?: return
        reset = null
        _state.update { it.copy(resetAuth = null, busy = false) }
        viewModelScope.launch {
            r.cancel()
            r.close()
        }
    }

    private fun onVerification(action: suspend (MatrixVerification) -> Unit) {
        val v = verification ?: return
        viewModelScope.launch {
            try {
                action(v)
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    fun accept() = onVerification { it.accept() }
    fun confirm() = onVerification { it.confirm() }
    fun mismatch() = onVerification { it.mismatch() }

    /** Cancels a running verification, or closes a finished one. */
    fun closeVerification() {
        val v = verification
        val finished = _state.value.phase.let { it is VerificationPhase.Done || it is VerificationPhase.Cancelled }
        if (v != null && !finished) onVerification { it.cancel() }
        verificationJob?.cancel()
        _state.update { it.copy(phase = null) }
    }

    override fun onCleared() {
        reset?.close()
        verification?.close()
    }
}

/**
 * Verification and recovery of one Matrix account's device: verify it with the recovery key or
 * another session (emoji comparison), set up recovery, or change the recovery key.
 */
@Composable
fun SecurityScreen(accountId: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val viewModel = coreViewModel(key = "security:$accountId") { SecurityViewModel(it, accountId, app) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val security = state.security
    val phase = state.phase
    val verified = security?.verification == DeviceVerification.VERIFIED

    val (title, subtitle) = when {
        state.newRecoveryKey != null -> stringResource(R.string.security_key_title) to stringResource(R.string.security_key_subtitle)
        phase != null -> stringResource(R.string.security_verify_title) to null
        security == null -> stringResource(R.string.security_title) to null
        verified -> stringResource(R.string.security_verified_title) to stringResource(R.string.security_verified_subtitle)
        security.verification == DeviceVerification.UNKNOWN ->
            stringResource(R.string.security_title) to stringResource(R.string.security_no_identity)
        else -> stringResource(R.string.security_verify_title) to stringResource(R.string.security_verify_subtitle)
    }

    AuthScaffold(network = NetworkKind.MATRIX, title = title, subtitle = subtitle, onBack = onBack, modifier = modifier) {
        val newKey = state.newRecoveryKey
        when {
            newKey != null -> NewRecoveryKey(newKey, onSaved = viewModel::keySaved)
            phase != null -> Verification(phase, viewModel)
            state.resetAuth != null -> ResetAuth(state.resetAuth!!, state.busy, viewModel)
            security == null -> CircularProgressIndicator()
            else -> {
                if (verified) {
                    StatusLine(ok = true, text = stringResource(R.string.security_device_verified))
                } else {
                    VerifyOptions(security, state.busy, viewModel)
                    ResetIdentityButton(state.busy, noIdentity = security.verification == DeviceVerification.UNKNOWN, viewModel)
                }
                RecoverySection(security, verified, state.busy, viewModel)
            }
        }
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
}

/** "Can't verify? Reset your identity", with a warning first. */
@Composable
private fun ResetIdentityButton(busy: Boolean, noIdentity: Boolean, viewModel: SecurityViewModel) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { confirming = true }, enabled = !busy) {
        Text(stringResource(if (noIdentity) R.string.security_set_up_identity else R.string.security_reset_identity))
    }
    if (confirming) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(if (noIdentity) R.string.security_set_up_identity else R.string.security_reset_title)) },
            text = { Text(stringResource(if (noIdentity) R.string.security_set_up_identity_text else R.string.security_reset_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    viewModel.startReset()
                }) {
                    Text(stringResource(if (noIdentity) R.string.security_continue else R.string.security_reset_confirm))
                }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** The second step of a reset: the account password, or approving it in the browser. */
@Composable
private fun ResetAuth(auth: IdentityResetAuth, busy: Boolean, viewModel: SecurityViewModel) {
    val context = LocalContext.current
    when (auth) {
        IdentityResetAuth.Password -> {
            var password by rememberSaveable { mutableStateOf("") }
            Text(stringResource(R.string.security_reset_password), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.security_password)) },
                singleLine = true,
                enabled = !busy,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (password.isNotEmpty()) viewModel.confirmReset(password) }),
                modifier = Modifier.fillMaxWidth(),
            )
            BusyButton(stringResource(R.string.security_reset_confirm), busy, enabled = password.isNotEmpty()) {
                viewModel.confirmReset(password)
            }
        }
        is IdentityResetAuth.Approve -> {
            Text(stringResource(R.string.security_reset_approve), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            OutlinedButton(
                onClick = {
                    try {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(auth.url)))
                    } catch (_: android.content.ActivityNotFoundException) {
                    }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.security_reset_open_browser)) }
            BusyButton(stringResource(R.string.security_reset_approved), busy, enabled = true) { viewModel.confirmReset(null) }
        }
        IdentityResetAuth.Done -> Unit
    }
    TextButton(onClick = viewModel::cancelReset) { Text(stringResource(R.string.action_cancel)) }
}

@Composable
private fun StatusLine(ok: Boolean, text: String) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(16.dp),
        ) {
            Icon(
                if (ok) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            androidx.compose.foundation.layout.Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun VerifyOptions(security: SecurityState, busy: Boolean, viewModel: SecurityViewModel) {
    var key by rememberSaveable { mutableStateOf("") }
    if (security.canVerifyWithOtherDevice) {
        Button(onClick = viewModel::verifyWithOtherDevice, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text(stringResource(R.string.security_use_other_device))
        }
        Text(
            stringResource(R.string.security_or),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (security.recovery != RecoveryStatus.DISABLED) {
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            label = { Text(stringResource(R.string.security_recovery_key)) },
            supportingText = { Text(stringResource(R.string.security_recovery_key_hint)) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (key.isNotBlank()) viewModel.recover(key) }),
            modifier = Modifier.fillMaxWidth(),
        )
        BusyButton(stringResource(R.string.security_continue), busy, enabled = key.isNotBlank(), outlined = security.canVerifyWithOtherDevice) {
            viewModel.recover(key)
        }
    } else if (!security.canVerifyWithOtherDevice) {
        Text(
            stringResource(R.string.security_no_way),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RecoverySection(security: SecurityState, verified: Boolean, busy: Boolean, viewModel: SecurityViewModel) {
    // Setting up or changing recovery from an unverified device would store incomplete secrets.
    if (!verified) return
    when (security.recovery) {
        RecoveryStatus.ENABLED -> {
            StatusLine(ok = true, text = stringResource(R.string.security_recovery_on))
            BusyButton(stringResource(R.string.security_change_key), busy, enabled = true, outlined = true, onClick = viewModel::resetRecoveryKey)
        }
        RecoveryStatus.DISABLED -> {
            StatusLine(ok = false, text = stringResource(R.string.security_recovery_off))
            BusyButton(stringResource(R.string.security_set_up_recovery), busy, enabled = true, onClick = viewModel::enableRecovery)
        }
        RecoveryStatus.INCOMPLETE -> {
            StatusLine(ok = false, text = stringResource(R.string.security_recovery_incomplete))
            VerifyOptions(security.copy(canVerifyWithOtherDevice = false), busy, viewModel)
        }
        RecoveryStatus.UNKNOWN -> Unit
    }
}

@Composable
private fun BusyButton(text: String, busy: Boolean, enabled: Boolean, outlined: Boolean = false, onClick: () -> Unit) {
    val modifier = Modifier.fillMaxWidth().height(52.dp)
    val content: @Composable () -> Unit = {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text(text)
    }
    if (outlined) {
        OutlinedButton(onClick = onClick, enabled = enabled && !busy, modifier = modifier) { content() }
    } else {
        Button(onClick = onClick, enabled = enabled && !busy, modifier = modifier) { content() }
    }
}

@Composable
private fun NewRecoveryKey(key: String, onSaved: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Text(
            key,
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 1.sp),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(20.dp),
        )
    }
    OutlinedButton(
        onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Recovery key", key))) } },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.share_copy)) }
    Button(onClick = onSaved, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Text(stringResource(R.string.security_key_saved))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Verification(phase: VerificationPhase, viewModel: SecurityViewModel) {
    when (phase) {
        VerificationPhase.Waiting -> {
            CircularProgressIndicator()
            Text(
                stringResource(R.string.security_waiting),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            TextButton(onClick = viewModel::closeVerification) { Text(stringResource(R.string.action_cancel)) }
        }
        VerificationPhase.Incoming -> {
            Text(stringResource(R.string.security_incoming), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Button(onClick = viewModel::accept, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.security_start))
            }
            TextButton(onClick = viewModel::closeVerification) { Text(stringResource(R.string.invite_decline)) }
        }
        is VerificationPhase.CompareEmojis -> {
            Text(stringResource(R.string.security_compare), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                phase.emojis.forEach { EmojiCell(it) }
            }
            Button(onClick = viewModel::confirm, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.security_match))
            }
            OutlinedButton(onClick = viewModel::mismatch, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.security_no_match))
            }
        }
        VerificationPhase.Confirmed -> {
            CircularProgressIndicator()
            Text(stringResource(R.string.security_confirmed), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        }
        VerificationPhase.Done -> {
            StatusLine(ok = true, text = stringResource(R.string.security_done))
            Button(onClick = viewModel::closeVerification, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.security_continue))
            }
        }
        is VerificationPhase.Cancelled -> {
            StatusLine(ok = false, text = stringResource(R.string.security_cancelled, phase.reason))
            OutlinedButton(onClick = viewModel::closeVerification, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.security_continue))
            }
        }
    }
}

@Composable
private fun EmojiCell(emoji: VerificationEmoji) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp)) {
        Text(emoji.symbol, fontSize = 40.sp)
        Text(emoji.description, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
    }
}
