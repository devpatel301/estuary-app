package chat.estuary.ui.matrix

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.MatrixVerification
import chat.estuary.core.NetworkKind
import chat.estuary.core.UserTrust
import chat.estuary.core.VerificationPhase
import chat.estuary.core.phaseFlow
import chat.estuary.core.userMessage
import chat.estuary.ui.chatinfo.InfoRow
import chat.estuary.ui.common.AuthScaffold
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.security.StatusLine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VerifyUserState(
    /** `null` while loading. */
    val trust: UserTrust? = null,
    /** An emoji verification in progress and where it is. */
    val phase: VerificationPhase? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

/** Verifying another Matrix user [userId] from account [accountId]: their status, and emojis. */
class VerifyUserViewModel(
    private val holder: CoreHolder,
    private val accountId: String,
    private val userId: String,
    app: EstuaryApplication,
) : ViewModel() {
    private val _state = MutableStateFlow(VerifyUserState())
    val state: StateFlow<VerifyUserState> = _state.asStateFlow()

    private var verification: MatrixVerification? = null
    private var verificationJob: Job? = null

    init {
        reload()
        // A request from this person that the user chose to start.
        app.pendingVerification.value
            ?.takeIf { (account, incoming) -> account == accountId && incoming.otherUserId() == userId }
            ?.let { (_, incoming) ->
                app.pendingVerification.value = null
                follow(incoming)
            }
    }

    private fun reload() {
        viewModelScope.launch {
            try {
                val trust = holder.get().matrixUserTrust(accountId, userId)
                _state.update { it.copy(trust = trust) }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    private fun follow(v: MatrixVerification) {
        verificationJob?.cancel()
        verification?.close()
        verification = v
        verificationJob = viewModelScope.launch {
            v.phaseFlow().collect { phase ->
                _state.update { it.copy(phase = phase) }
                if (phase is VerificationPhase.Done) reload()
            }
        }
    }

    private fun run(action: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    fun start() = run { follow(holder.get().matrixVerifyUser(accountId, userId)) }

    fun acceptIdentity() = run {
        holder.get().matrixAcceptIdentity(accountId, userId)
        _state.update { it.copy(trust = holder.get().matrixUserTrust(accountId, userId)) }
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
        val finished = _state.value.phase.let { it is VerificationPhase.Done || it is VerificationPhase.Cancelled }
        if (verification != null && !finished) onVerification { it.cancel() }
        verificationJob?.cancel()
        _state.update { it.copy(phase = null) }
    }

    override fun onCleared() {
        verification?.close()
    }
}

/**
 * Verifying another person: whether they are verified, and an emoji comparison with them (in
 * the direct chat). Also accepts a changed identity. [name] is how they are shown.
 */
@Composable
fun VerifyUserScreen(accountId: String, userId: String, name: String?, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val viewModel = coreViewModel(key = "verify:$accountId:$userId") { VerifyUserViewModel(it, accountId, userId, app) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val shownName = name?.takeIf { it.isNotBlank() } ?: userId
    val phase = state.phase
    val trust = state.trust
    val bigButton = Modifier.fillMaxWidth().height(52.dp)

    AuthScaffold(
        network = NetworkKind.MATRIX,
        title = stringResource(R.string.matrix_verify_title, shownName),
        subtitle = userId,
        onBack = onBack,
        modifier = modifier,
    ) {
        when {
            phase != null -> SasVerificationPanel(
                phase = phase,
                otherName = shownName,
                onAccept = viewModel::accept,
                onConfirm = viewModel::confirm,
                onMismatch = viewModel::mismatch,
                onClose = viewModel::closeVerification,
            )
            trust == null -> if (state.error == null) CircularProgressIndicator()
            else -> {
                StatusLine(ok = trust == UserTrust.VERIFIED, text = trustLabel(trust))
                trustExplanation(trust, shownName)?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
                when (trust) {
                    UserTrust.NOT_VERIFIED -> Button(onClick = viewModel::start, enabled = !state.busy, modifier = bigButton) {
                        Text(stringResource(R.string.security_start))
                    }
                    UserTrust.IDENTITY_CHANGED, UserTrust.VERIFICATION_BROKEN -> {
                        Button(onClick = viewModel::start, enabled = !state.busy, modifier = bigButton) {
                            Text(stringResource(if (trust == UserTrust.VERIFICATION_BROKEN) R.string.matrix_verify_again else R.string.matrix_verify))
                        }
                        OutlinedButton(onClick = viewModel::acceptIdentity, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.matrix_accept_identity))
                        }
                    }
                    UserTrust.VERIFIED, UserTrust.NO_IDENTITY, UserTrust.YOURSELF -> Unit
                }
                if (state.busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
}

/** A short label for how far someone is trusted. */
@Composable
internal fun trustLabel(trust: UserTrust): String = stringResource(
    when (trust) {
        UserTrust.VERIFIED, UserTrust.YOURSELF -> R.string.matrix_trust_verified
        UserTrust.NOT_VERIFIED -> R.string.matrix_trust_not_verified
        UserTrust.IDENTITY_CHANGED, UserTrust.VERIFICATION_BROKEN -> R.string.matrix_trust_changed
        UserTrust.NO_IDENTITY -> R.string.matrix_trust_no_identity
    },
)

@Composable
private fun trustExplanation(trust: UserTrust, name: String): String? = when (trust) {
    UserTrust.VERIFIED -> stringResource(R.string.matrix_trust_verified_text, name)
    UserTrust.NOT_VERIFIED -> stringResource(R.string.matrix_trust_not_verified_text, name)
    UserTrust.IDENTITY_CHANGED -> stringResource(R.string.matrix_trust_changed_text, name)
    UserTrust.VERIFICATION_BROKEN -> stringResource(R.string.matrix_trust_broken_text, name)
    UserTrust.NO_IDENTITY -> stringResource(R.string.matrix_trust_no_identity_text, name)
    UserTrust.YOURSELF -> null
}

/**
 * A row for chat info: whether [userId] (the other person of a Matrix direct chat) is verified;
 * [onClick] opens their verification.
 */
@Composable
fun PeerVerificationRow(accountId: String, userId: String, onClick: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val trust by produceState<UserTrust?>(null, accountId, userId) {
        value = try {
            app.core.get().matrixUserTrust(accountId, userId)
        } catch (_: CoreException) {
            null
        }
    }
    InfoRow(
        Icons.Default.Lock,
        stringResource(R.string.matrix_verification),
        trust?.let { trustLabel(it) },
        danger = trust == UserTrust.IDENTITY_CHANGED || trust == UserTrust.VERIFICATION_BROKEN,
        onClick = onClick,
    )
}

/** Whether there is something to do about someone's verification. */
internal val UserTrust.needsAction: Boolean
    get() = this == UserTrust.NOT_VERIFIED || this == UserTrust.IDENTITY_CHANGED || this == UserTrust.VERIFICATION_BROKEN

/** An icon and label for someone's verification status, for profiles. */
@Composable
internal fun TrustBadge(trust: UserTrust, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val (icon, tint) = when (trust) {
        UserTrust.VERIFIED, UserTrust.YOURSELF -> Icons.Default.CheckCircle to colors.primary
        UserTrust.IDENTITY_CHANGED, UserTrust.VERIFICATION_BROKEN -> Icons.Default.Warning to colors.error
        UserTrust.NOT_VERIFIED, UserTrust.NO_IDENTITY -> Icons.Default.Info to colors.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(trustLabel(trust), style = MaterialTheme.typography.labelLarge, color = tint)
    }
}
