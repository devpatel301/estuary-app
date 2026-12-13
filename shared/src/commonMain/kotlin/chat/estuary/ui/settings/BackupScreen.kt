package chat.estuary.ui.settings

import androidx.compose.runtime.getValue
import chat.estuary.backup.AppBackup
import chat.estuary.app.LocalApp
import chat.estuary.backup.BackupException
import chat.estuary.backup.WrongBackupPassphrase
import chat.estuary.platform.localToday
import chat.estuary.platform.rememberDocumentCreator
import chat.estuary.platform.rememberDocumentPicker
import androidx.compose.runtime.setValue
import org.jetbrains.compose.resources.StringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import chat.estuary.core.CoreException
import chat.estuary.core.userMessage
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * Settings › Backup: save everything (accounts and their keys, chats, settings) to one file
 * locked with a passphrase, or restore such a file, e.g. on a new phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(onBack: () -> Unit) {
    // Only offered where the app has backups (Settings has no row otherwise).
    val backup = LocalApp.current.backup ?: return
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf<StringResource?>(null) }
    var askExportPassphrase by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    var restoreFrom by remember { mutableStateOf<String?>(null) }
    var restartNeeded by remember { mutableStateOf(false) }
    val saved = stringResource(Res.string.backup_saved)
    val wrong = stringResource(Res.string.backup_wrong_passphrase)
    val failed = stringResource(Res.string.backup_failed)

    val create = rememberDocumentCreator("application/octet-stream") { uri ->
        val passphrase = exportPassphrase
        exportPassphrase = null
        if (uri == null || passphrase == null) return@rememberDocumentCreator
        busy = Res.string.backup_saving
        scope.launch {
            try {
                backup.export(uri, passphrase)
                snackbar.showSnackbar(saved)
            } catch (e: CoreException) {
                snackbar.showSnackbar(e.userMessage())
            } catch (e: BackupException) {
                snackbar.showSnackbar(failed.replace("%1\$s", e.message.orEmpty()))
            } finally {
                passphrase.fill(' ')
                busy = null
            }
        }
    }
    val open = rememberDocumentPicker { uris -> uris.firstOrNull()?.let { restoreFrom = it } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
                title = { Text(stringResource(Res.string.backup_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(padding).padding(horizontal = 24.dp, vertical = 8.dp).verticalScroll(rememberScrollState()),
        ) {
            Text(stringResource(Res.string.backup_intro), style = MaterialTheme.typography.bodyMedium)
            Button(
                enabled = busy == null,
                onClick = { askExportPassphrase = true },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.backup_export)) }
            Text(stringResource(Res.string.backup_restore_intro), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(
                enabled = busy == null,
                onClick = open,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(Res.string.backup_restore)) }
            busy?.let { what ->
                Text(stringResource(what), style = MaterialTheme.typography.labelLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }

    if (askExportPassphrase) {
        PassphraseSheet(
            title = stringResource(Res.string.backup_export),
            text = stringResource(Res.string.backup_passphrase_new),
            confirm = true,
            onDismiss = { askExportPassphrase = false },
        ) { passphrase ->
            askExportPassphrase = false
            exportPassphrase = passphrase
            create("estuary-backup-${localToday()}.${AppBackup.EXTENSION}")
        }
    }
    restoreFrom?.let { uri ->
        PassphraseSheet(
            title = stringResource(Res.string.backup_restore),
            text = stringResource(Res.string.backup_restore_warning),
            confirm = false,
            onDismiss = { restoreFrom = null },
        ) { passphrase ->
            restoreFrom = null
            busy = Res.string.backup_opening
            scope.launch {
                try {
                    backup.prepareRestore(uri, passphrase)
                    restartNeeded = true
                } catch (_: WrongBackupPassphrase) {
                    snackbar.showSnackbar(wrong)
                } catch (e: BackupException) {
                    snackbar.showSnackbar(failed.replace("%1\$s", e.message.orEmpty()))
                } finally {
                    passphrase.fill(' ')
                    busy = null
                }
            }
        }
    }
    if (restartNeeded) {
        SheetDialog(
            onDismissRequest = {},
            title = { Text(stringResource(Res.string.backup_restart_title)) },
            text = { Text(stringResource(Res.string.backup_restart_text)) },
            confirmButton = { TextButton(onClick = backup::restart) { Text(stringResource(Res.string.backup_restart)) } },
        )
    }
}

/** The passphrase: twice for a new backup ([confirm]), once to open one. */
@Composable
private fun PassphraseSheet(title: String, text: String, confirm: Boolean, onDismiss: () -> Unit, onDone: (CharArray) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val long = first.length >= AppBackup.MIN_PASSPHRASE
    val ok = long && (!confirm || first == second)
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                OutlinedTextField(
                    value = first,
                    onValueChange = { first = it },
                    label = { Text(stringResource(Res.string.backup_passphrase)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = if (confirm && !long) {
                        { Text(stringResource(Res.string.backup_passphrase_short, AppBackup.MIN_PASSPHRASE)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirm) {
                    OutlinedTextField(
                        value = second,
                        onValueChange = { second = it },
                        label = { Text(stringResource(Res.string.backup_passphrase_again)) },
                        singleLine = true,
                        isError = second.isNotEmpty() && second != first,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onDone(first.toCharArray()) }) { Text(stringResource(Res.string.backup_continue)) }
        },
    )
}
