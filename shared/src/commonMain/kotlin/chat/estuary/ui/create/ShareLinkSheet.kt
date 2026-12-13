package chat.estuary.ui.create

import chat.estuary.app.LocalApp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.resources.*
import chat.estuary.ui.common.AppPopup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import chat.estuary.core.Account
import chat.estuary.core.EstuaryCore
import chat.estuary.core.NetworkKind
import chat.estuary.ui.whatsapp.QrCode
import kotlinx.coroutines.launch
import chat.estuary.core.QrMatrix
import org.jetbrains.compose.resources.stringResource

/** A link others can open to start a chat with this account. */
fun inviteLink(account: Account): String = when (account.network) {
    NetworkKind.MATRIX -> "https://matrix.to/#/${account.userId}"
    NetworkKind.WHATS_APP -> "https://wa.me/${account.userId.filter(Char::isDigit)}"
}

/** Shows one account's invite link as a QR code, to share or copy. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareLinkSheet(core: EstuaryCore?, accounts: List<Account>, onDismiss: () -> Unit) {
    var selected by remember { mutableStateOf(accounts.firstOrNull()) }
    val platform = LocalApp.current.platform
    val scope = rememberCoroutineScope()
    AppPopup(onDismissRequest = onDismiss) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp),
        ) {
            Text(stringResource(Res.string.share_title), style = MaterialTheme.typography.titleLarge)
            if (accounts.size > 1) {
                AccountPicker(accounts, selected, onSelect = { selected = it })
            }
            val account = selected ?: return@Column
            val link = inviteLink(account)
            val qr by produceState(initialValue = null as QrMatrix?, core, link) {
                value = core?.qrCode(link)
            }
            qr?.let { QrCode(it, Modifier.widthIn(max = 240.dp).fillMaxWidth().padding(horizontal = 48.dp)) }
            Text(
                link,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Text(
                stringResource(
                    if (account.network == NetworkKind.MATRIX) Res.string.share_hint_matrix else Res.string.share_hint_whatsapp,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = {
                    platform.copyText(link, link)
                }) { Text(stringResource(Res.string.share_copy)) }
                Button(onClick = { platform.shareText(link) }) { Text(stringResource(Res.string.share_action)) }
            }
        }
    }
}
