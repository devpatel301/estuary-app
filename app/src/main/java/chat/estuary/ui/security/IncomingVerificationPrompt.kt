package chat.estuary.ui.security

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.MatrixVerification
import chat.estuary.core.verificationRequests

/**
 * Asks whether to verify when another of the user's Matrix sessions requests it, or another
 * person does; [onOpen] shows the verification screen for that account (and person: their user
 * ID, `null` for the user's own sessions).
 */
@Composable
fun IncomingVerificationPrompt(onOpen: (accountId: String, otherUserId: String?) -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    var request by remember { mutableStateOf<Pair<String, MatrixVerification>?>(null) }
    LaunchedEffect(app) {
        app.core.get().verificationRequests().collect { request = it }
    }
    val current = request ?: return
    val other = remember(current) { current.second.otherUserId() }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.security_request_title)) },
        text = {
            Text(
                if (other == null) stringResource(R.string.security_request_body) else stringResource(R.string.matrix_request_user_body, other),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                app.pendingVerification.value = current
                request = null
                onOpen(current.first, other)
            }) { Text(stringResource(R.string.security_start)) }
        },
        dismissButton = {
            TextButton(onClick = {
                request = null
                current.second.close()
            }) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
