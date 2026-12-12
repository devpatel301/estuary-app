package chat.estuary.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.backup.Backup
import chat.estuary.core.CoreException
import chat.estuary.core.userMessage
import chat.estuary.ui.common.SheetDialog
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDate
import kotlin.system.exitProcess

/**
 * Settings › Backup: save everything (accounts and their keys, chats, settings) to one file
 * locked with a passphrase, or restore such a file, e.g. on a new phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var busy by remember { mutableStateOf<Int?>(null) }
    var askExportPassphrase by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    var restoreFrom by remember { mutableStateOf<Uri?>(null) }
    var restartNeeded by remember { mutableStateOf(false) }
    val saved = stringResource(R.string.backup_saved)
    val wrong = stringResource(R.string.backup_wrong_passphrase)
    val failed = stringResource(R.string.backup_failed)

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val passphrase = exportPassphrase
        exportPassphrase = null
        if (uri == null || passphrase == null) return@rememberLauncherForActivityResult
        busy = R.string.backup_saving
        scope.launch {
            try {
                Backup.export(app, uri, passphrase)
                snackbar.showSnackbar(saved)
            } catch (e: CoreException) {
                snackbar.showSnackbar(e.userMessage())
            } catch (e: IOException) {
                snackbar.showSnackbar(failed.format(e.message.orEmpty()))
            } finally {
                passphrase.fill(' ')
                busy = null
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreFrom = uri
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) } },
                title = { Text(stringResource(R.string.backup_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(padding).padding(horizontal = 24.dp, vertical = 8.dp).verticalScroll(rememberScrollState()),
        ) {
            Text(stringResource(R.string.backup_intro), style = MaterialTheme.typography.bodyMedium)
            Button(
                enabled = busy == null,
                onClick = { askExportPassphrase = true },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.backup_export)) }
            Text(stringResource(R.string.backup_restore_intro), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(
                enabled = busy == null,
                onClick = { open.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.backup_restore)) }
            busy?.let { what ->
                Text(stringResource(what), style = MaterialTheme.typography.labelLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }

    if (askExportPassphrase) {
        PassphraseSheet(
            title = stringResource(R.string.backup_export),
            text = stringResource(R.string.backup_passphrase_new),
            confirm = true,
            onDismiss = { askExportPassphrase = false },
        ) { passphrase ->
            askExportPassphrase = false
            exportPassphrase = passphrase
            create.launch("estuary-backup-${LocalDate.now()}.${Backup.EXTENSION}")
        }
    }
    restoreFrom?.let { uri ->
        PassphraseSheet(
            title = stringResource(R.string.backup_restore),
            text = stringResource(R.string.backup_restore_warning),
            confirm = false,
            onDismiss = { restoreFrom = null },
        ) { passphrase ->
            restoreFrom = null
            busy = R.string.backup_opening
            scope.launch {
                try {
                    Backup.prepareRestore(app, uri, passphrase)
                    restartNeeded = true
                } catch (_: Backup.WrongPassphrase) {
                    snackbar.showSnackbar(wrong)
                } catch (e: IOException) {
                    snackbar.showSnackbar(failed.format(e.message.orEmpty()))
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
            title = { Text(stringResource(R.string.backup_restart_title)) },
            text = { Text(stringResource(R.string.backup_restart_text)) },
            confirmButton = { TextButton(onClick = { restart(context) }) { Text(stringResource(R.string.backup_restart)) } },
        )
    }
}

/** The passphrase: twice for a new backup ([confirm]), once to open one. */
@Composable
private fun PassphraseSheet(title: String, text: String, confirm: Boolean, onDismiss: () -> Unit, onDone: (CharArray) -> Unit) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val long = first.length >= Backup.MIN_PASSPHRASE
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
                    label = { Text(stringResource(R.string.backup_passphrase)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = if (confirm && !long) {
                        { Text(stringResource(R.string.backup_passphrase_short, Backup.MIN_PASSPHRASE)) }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirm) {
                    OutlinedTextField(
                        value = second,
                        onValueChange = { second = it },
                        label = { Text(stringResource(R.string.backup_passphrase_again)) },
                        singleLine = true,
                        isError = second.isNotEmpty() && second != first,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onDone(first.toCharArray()) }) { Text(stringResource(R.string.backup_continue)) }
        },
    )
}

/** Starts the app again, so a restored backup is put in place before anything opens it. */
private fun restart(context: Context) {
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
        context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }
    exitProcess(0)
}
