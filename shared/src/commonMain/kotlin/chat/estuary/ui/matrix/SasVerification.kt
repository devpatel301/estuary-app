package chat.estuary.ui.matrix

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import chat.estuary.core.VerificationEmoji
import chat.estuary.core.VerificationPhase
import chat.estuary.resources.*
import chat.estuary.ui.security.StatusLine
import org.jetbrains.compose.resources.stringResource

/**
 * One emoji (SAS) verification as it goes: waiting, an incoming request to accept, the emojis to
 * compare, then the outcome. [otherName] is the person being verified, or `null` for one of the
 * user's own sessions. [onClose] cancels a running verification or closes a finished one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SasVerificationPanel(
    phase: VerificationPhase,
    otherName: String?,
    onAccept: () -> Unit,
    onConfirm: () -> Unit,
    onMismatch: () -> Unit,
    onClose: () -> Unit,
) {
    val bigButton = Modifier.fillMaxWidth().height(52.dp)
    when (phase) {
        VerificationPhase.Waiting -> {
            CircularProgressIndicator()
            Text(
                if (otherName == null) stringResource(Res.string.security_waiting) else stringResource(Res.string.matrix_verify_waiting_user, otherName),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            TextButton(onClick = onClose) { Text(stringResource(Res.string.action_cancel)) }
        }
        VerificationPhase.Incoming -> {
            Text(
                if (otherName == null) stringResource(Res.string.security_incoming) else stringResource(Res.string.matrix_verify_incoming_user, otherName),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onAccept, modifier = bigButton) { Text(stringResource(Res.string.security_start)) }
            TextButton(onClick = onClose) { Text(stringResource(Res.string.invite_decline)) }
        }
        is VerificationPhase.CompareEmojis -> {
            Text(
                if (otherName == null) stringResource(Res.string.security_compare) else stringResource(Res.string.matrix_verify_compare_user, otherName),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                phase.emojis.forEach { EmojiCell(it) }
            }
            Button(onClick = onConfirm, modifier = bigButton) { Text(stringResource(Res.string.security_match)) }
            OutlinedButton(onClick = onMismatch, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.security_no_match))
            }
        }
        VerificationPhase.Confirmed -> {
            CircularProgressIndicator()
            Text(
                if (otherName == null) stringResource(Res.string.security_confirmed) else stringResource(Res.string.matrix_verify_confirmed_user, otherName),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
        }
        VerificationPhase.Done -> {
            StatusLine(
                ok = true,
                text = if (otherName == null) stringResource(Res.string.security_done) else stringResource(Res.string.matrix_verify_done_user, otherName),
            )
            Button(onClick = onClose, modifier = bigButton) { Text(stringResource(Res.string.security_continue)) }
        }
        is VerificationPhase.Cancelled -> {
            StatusLine(ok = false, text = stringResource(Res.string.security_cancelled, phase.reason))
            OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.security_continue))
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
