package chat.estuary.ui.matrix

import chat.estuary.platform.rememberDocumentPicker
import chat.estuary.platform.rememberDocumentCreator
import chat.estuary.platform.Platform
import chat.estuary.app.LocalApp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.jetbrains.compose.resources.getPluralString
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import chat.estuary.core.CoreException
import chat.estuary.core.CoreHolder
import chat.estuary.core.userMessage
import chat.estuary.ui.common.coreViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

data class KeyFileState(
    val busy: Boolean = false,
    /** The outcome of the last export or import, or what went wrong. */
    val message: String? = null,
    val isError: Boolean = false,
)

/**
 * Exports and imports a Matrix account's message keys through files the user picks. The core
 * works with paths, so the file goes through the app's cache directory; the copy there is
 * deleted right afterwards. Passphrases live only in memory, never in saved state.
 */
class KeyFileViewModel(private val holder: CoreHolder, private val platform: Platform, private val accountId: String) : ViewModel() {
    private val _state = MutableStateFlow(KeyFileState())
    val state: StateFlow<KeyFileState> = _state.asStateFlow()

    /** The passphrase for the export, while the user picks where to save it. */
    private var exportPassphrase: String? = null

    fun prepareExport(passphrase: String) {
        exportPassphrase = passphrase
    }

    fun cancelExport() {
        exportPassphrase = null
    }

    fun export(target: String) {
        val passphrase = exportPassphrase ?: return
        exportPassphrase = null
        work { temp ->
            val count = holder.get().matrixExportRoomKeys(accountId, temp, passphrase)
            platform.copyToUri(temp, target)
            val n = count.toInt().coerceAtLeast(0)
            getPluralString(Res.plurals.matrix_keys_exported, n, n)
        }
    }

    fun import(source: String, passphrase: String) {
        work { temp ->
            platform.copyFromUri(source, temp)
            val result = holder.get().matrixImportRoomKeys(accountId, temp, passphrase)
            val imported = result.imported.toInt().coerceAtLeast(0)
            getPluralString(Res.plurals.matrix_keys_imported, imported, imported, result.total.toInt())
        }
    }

    /** Runs [block] with a fresh temporary file in the cache, deleted afterwards. */
    private fun work(block: suspend (String) -> String) {
        if (_state.value.busy) return
        _state.update { KeyFileState(busy = true) }
        viewModelScope.launch {
            var temp: String? = null
            try {
                temp = platform.tempFile("keys", "txt")
                val done = block(temp)
                _state.update { KeyFileState(message = done) }
            } catch (e: CoreException) {
                _state.update { KeyFileState(message = e.userMessage(), isError = true) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Reading or writing the chosen file (no access, no space).
                _state.update { KeyFileState(message = e.message ?: e.toString(), isError = true) }
            } finally {
                temp?.let { platform.deleteFile(it) }
            }
        }
    }

    override fun onCleared() {
        exportPassphrase = null
    }
}

/**
 * "Keys file" on the security screen: export the account's message keys to a file protected by
 * a passphrase (typed twice), or import keys from such a file.
 */
@Composable
fun KeyFileSection(accountId: String) {
    val platform = LocalApp.current.platform
    val viewModel = coreViewModel(key = "keyfile:$accountId") { KeyFileViewModel(it, platform, accountId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf<KeyDialog?>(null) }
    var importFrom by remember { mutableStateOf<String?>(null) }

    val saveTo = rememberDocumentCreator("text/plain") { uri ->
        if (uri != null) viewModel.export(uri) else viewModel.cancelExport()
    }
    val openFrom = rememberDocumentPicker(listOf("text/plain", "application/octet-stream", "*/*")) { uris ->
        run {
            importFrom = uris.first()
            asking = KeyDialog.Import
        }
    }
    val fileName = stringResource(Res.string.matrix_keys_file_name)

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            stringResource(Res.string.matrix_keys_section),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(Res.string.matrix_keys_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { asking = KeyDialog.Export }, enabled = !state.busy) {
                Text(stringResource(Res.string.matrix_keys_export))
            }
            OutlinedButton(
                onClick = { openFrom() },
                enabled = !state.busy,
            ) { Text(stringResource(Res.string.matrix_keys_import)) }
        }
        if (state.busy) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(Res.string.matrix_keys_working), style = MaterialTheme.typography.bodyMedium)
            }
        }
        state.message?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }

    when (asking) {
        KeyDialog.Export -> PassphraseDialog(
            title = stringResource(Res.string.matrix_keys_export_title),
            text = stringResource(Res.string.matrix_keys_export_text),
            twice = true,
            onDismiss = { asking = null },
        ) { passphrase ->
            asking = null
            viewModel.prepareExport(passphrase)
            saveTo(fileName)
        }
        KeyDialog.Import -> PassphraseDialog(
            title = stringResource(Res.string.matrix_keys_import_title),
            text = stringResource(Res.string.matrix_keys_import_text),
            twice = false,
            onDismiss = {
                asking = null
                importFrom = null
            },
        ) { passphrase ->
            asking = null
            importFrom?.let { viewModel.import(it, passphrase) }
            importFrom = null
        }
        null -> Unit
    }
}

private enum class KeyDialog { Export, Import }

/** Asks for a passphrase; [twice]: typed a second time to catch typos (for a new one). */
@Composable
private fun PassphraseDialog(
    title: String,
    text: String,
    twice: Boolean,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    val mismatch = twice && second.isNotEmpty() && first != second
    val ready = first.isNotEmpty() && (!twice || first == second)
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text)
                OutlinedTextField(
                    value = first,
                    onValueChange = { first = it },
                    label = { Text(stringResource(Res.string.matrix_keys_passphrase)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (twice) {
                    OutlinedTextField(
                        value = second,
                        onValueChange = { second = it },
                        label = { Text(stringResource(Res.string.matrix_keys_passphrase_again)) },
                        singleLine = true,
                        isError = mismatch,
                        supportingText = if (mismatch) {
                            { Text(stringResource(Res.string.matrix_keys_mismatch)) }
                        } else {
                            null
                        },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(first) }, enabled = ready) {
                Text(stringResource(if (twice) Res.string.matrix_keys_choose_file else Res.string.matrix_keys_import))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}
