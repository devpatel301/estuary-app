package chat.estuary.ui.settings

import chat.estuary.ui.common.SheetDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.Account
import chat.estuary.prefs.AccountLook
import chat.estuary.ui.common.ACCOUNT_COLORS
import chat.estuary.ui.common.LocalAccountLooks

/** Longest account label: it shows in a chat's top bar and in notifications. */
private const val MAX_LABEL = 24

/**
 * The account's label and colour, which tell it apart from the user's other accounts on the same
 * network (in the chat list, a chat's top bar, notifications and account lists).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountLookDialog(account: Account, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val current = LocalAccountLooks.current.of(account.id)
    val stored = app.prefs.current.accountLooks[account.id]
    var label by remember { mutableStateOf(stored?.label.orEmpty()) }
    var color by remember { mutableStateOf(current?.colorIndex ?: 0) }
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_look_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.account_look_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.replace('\n', ' ').take(MAX_LABEL) },
                    label = { Text(stringResource(R.string.account_look_label)) },
                    placeholder = { Text(account.displayName ?: account.userId) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.account_look_color), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ACCOUNT_COLORS.forEachIndexed { index, swatch ->
                        ColorSwatch(swatch, selected = index == color, number = index + 1) { color = index }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                app.prefs.update { prefs ->
                    val look = AccountLook(label = label.trim().ifEmpty { null }, color = color)
                    prefs.copy(accountLooks = prefs.accountLooks + (account.id to look))
                }
                onDismiss()
            }) { Text(stringResource(R.string.ci_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ColorSwatch(color: Color, selected: Boolean, number: Int, onClick: () -> Unit) {
    val description = stringResource(R.string.account_look_color_n, number)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description }
            .background(color, CircleShape),
    ) {
        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}
