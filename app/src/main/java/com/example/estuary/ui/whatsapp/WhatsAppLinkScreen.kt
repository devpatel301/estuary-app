package com.example.estuary.ui.whatsapp

import android.content.ClipData
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.estuary.R
import com.example.estuary.core.QrMatrix
import com.example.estuary.service.SyncService
import com.example.estuary.ui.common.coreViewModel
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * Links WhatsApp: scan a QR code with the phone, or type a pairing code on it. With
 * [relinkAccountId], links an account the phone had unlinked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppLinkScreen(
    onBack: () -> Unit,
    onLinked: () -> Unit,
    modifier: Modifier = Modifier,
    relinkAccountId: String? = null,
) {
    val appContext = LocalContext.current.applicationContext
    val viewModel = coreViewModel(key = "whatsapp-link:${relinkAccountId.orEmpty()}") {
        WhatsAppLinkViewModel(
            it,
            relinkAccountId,
            object : ConnectionKeeper {
                override fun hold() = SyncService.keepAlive(appContext)
                override fun release(after: Duration) = SyncService.release(appContext, after)
            },
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.done.collect { onLinked() } }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (relinkAccountId == null) R.string.whatsapp_link_title else R.string.whatsapp_relink_title,
                        ),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth(),
            ) {
                val phase = state.phase
                when {
                    phase is LinkPhase.Failed -> Failed(phase.message, onRetry = viewModel::retry)
                    phase == LinkPhase.Pairing || phase == LinkPhase.Linked ->
                        Progress(stringResource(R.string.whatsapp_link_pairing))
                    // The code can be requested right away; the core waits for the connection.
                    state.usePhoneNumber -> PhoneNumberLink(state, viewModel)
                    phase is LinkPhase.ShowQr ->
                        QrLink(phase.qr, onUsePhoneNumber = { viewModel.setUsePhoneNumber(true) })
                    else -> Progress(stringResource(R.string.whatsapp_link_connecting))
                }
                Text(
                    stringResource(R.string.whatsapp_link_unofficial),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun QrLink(qr: QrMatrix, onUsePhoneNumber: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.whatsapp_link_scan),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        val description = stringResource(R.string.whatsapp_link_qr_description)
        QrCode(
            qr,
            Modifier
                .size(280.dp)
                .semantics { contentDescription = description },
        )
        TextButton(onClick = onUsePhoneNumber) { Text(stringResource(R.string.whatsapp_link_use_phone)) }
    }
}

@Composable
private fun PhoneNumberLink(state: LinkUiState, viewModel: WhatsAppLinkViewModel) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val code = state.pairCode
        if (code == null) {
            Text(
                stringResource(R.string.whatsapp_link_phone_intro),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            OutlinedTextField(
                value = state.phoneNumber,
                onValueChange = viewModel::onPhoneNumberChange,
                label = { Text(stringResource(R.string.start_chat_label_phone)) },
                supportingText = { Text(state.error ?: stringResource(R.string.start_chat_hint_phone)) },
                isError = state.error != null,
                singleLine = true,
                enabled = !state.requestingCode,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { viewModel.requestPairCode() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = viewModel::requestPairCode,
                enabled = !state.requestingCode && state.phoneNumber.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.requestingCode) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.whatsapp_link_get_code))
                }
            }
        } else {
            Text(
                stringResource(R.string.whatsapp_link_enter_code),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                code,
                style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 4.sp),
                color = MaterialTheme.colorScheme.primary,
            )
            val clipboard = LocalClipboard.current
            val scope = rememberCoroutineScope()
            OutlinedButton(onClick = {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("WhatsApp code", code.replace("-", ""))))
                }
            }) {
                Text(stringResource(R.string.whatsapp_link_copy_code))
            }
            Text(
                stringResource(R.string.whatsapp_link_waiting),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        TextButton(onClick = { viewModel.setUsePhoneNumber(false) }) {
            Text(stringResource(R.string.whatsapp_link_use_qr))
        }
    }
}

@Composable
private fun Progress(text: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
    ) {
        CircularProgressIndicator()
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Failed(message: String, onRetry: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
    ) {
        Text(
            message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onRetry) { Text(stringResource(R.string.whatsapp_link_retry)) }
    }
}

/**
 * Draws a QR code: dark modules on white with the standard four-module quiet zone, in both
 * themes (scanners need the contrast).
 */
@Composable
private fun QrCode(qr: QrMatrix, modifier: Modifier = Modifier) {
    val size = qr.size.toInt()
    Box(
        modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val quiet = 4
            val cell = this.size.minDimension / (size + 2 * quiet)
            for (row in 0 until size) {
                for (column in 0 until size) {
                    if (qr.modules[row * size + column]) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset((column + quiet) * cell, (row + quiet) * cell),
                            // A hair larger, so neighbouring modules don't show seams.
                            size = Size(cell + 0.5f, cell + 0.5f),
                        )
                    }
                }
            }
        }
    }
}
