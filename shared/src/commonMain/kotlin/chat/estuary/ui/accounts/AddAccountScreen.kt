package chat.estuary.ui.accounts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import chat.estuary.core.NetworkKind
import chat.estuary.resources.*
import chat.estuary.ui.common.AuthScaffold
import chat.estuary.ui.common.NetworkBadge
import chat.estuary.ui.theme.EstuaryTheme
import org.jetbrains.compose.resources.stringResource

/**
 * Choose which kind of account to add. Doubles as the welcome screen when there are no accounts
 * ([onBack] is then null).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddAccountScreen(
    onBack: (() -> Unit)?,
    onMatrix: () -> Unit,
    onWhatsApp: () -> Unit,
    modifier: Modifier = Modifier,
    /** On a phone without accounts yet: restore a backup instead. */
    onRestore: (() -> Unit)? = null,
) {
    AuthScaffold(
        network = null,
        title = stringResource(if (onBack == null) Res.string.welcome_title else Res.string.add_account_title),
        subtitle = stringResource(Res.string.add_account_subtitle),
        onBack = onBack,
        modifier = modifier,
    ) {
        NetworkChoice(
            network = NetworkKind.MATRIX,
            title = stringResource(Res.string.network_matrix),
            description = stringResource(Res.string.add_account_matrix_summary),
            onClick = onMatrix,
        )
        NetworkChoice(
            network = NetworkKind.WHATS_APP,
            title = stringResource(Res.string.network_whatsapp),
            description = stringResource(Res.string.add_account_whatsapp_summary),
            onClick = onWhatsApp,
        )
        if (onRestore != null) {
            androidx.compose.material3.TextButton(onClick = onRestore, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.add_account_restore))
            }
        }
    }
}

@Composable
private fun NetworkChoice(network: NetworkKind, title: String, description: String, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(16.dp),
        ) {
            NetworkBadge(network, Modifier.size(44.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun AddAccountPreview() {
    EstuaryTheme { AddAccountScreen(onBack = null, onMatrix = {}, onWhatsApp = {}) }
}
