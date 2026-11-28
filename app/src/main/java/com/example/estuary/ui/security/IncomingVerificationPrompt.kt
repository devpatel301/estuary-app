package com.example.estuary.ui.security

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
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.MatrixVerification
import com.example.estuary.core.verificationRequests

/**
 * Asks whether to verify this device when another of the user's Matrix sessions requests it;
 * [onOpen] shows the verification screen for that account.
 */
@Composable
fun IncomingVerificationPrompt(onOpen: (accountId: String) -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    var request by remember { mutableStateOf<Pair<String, MatrixVerification>?>(null) }
    LaunchedEffect(app) {
        app.core.get().verificationRequests().collect { request = it }
    }
    val current = request ?: return
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.security_request_title)) },
        text = { Text(stringResource(R.string.security_request_body)) },
        confirmButton = {
            TextButton(onClick = {
                app.pendingVerification.value = current
                request = null
                onOpen(current.first)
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
