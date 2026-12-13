package chat.estuary.ui.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.app.LocalApp
import chat.estuary.platform.toast
import chat.estuary.resources.*
import chat.estuary.ui.common.AppPopup
import org.jetbrains.compose.resources.stringResource

/** The on-device translation of a message, while there is one to show. */
@Composable
fun TranslationSheet() {
    val platform = LocalApp.current.platform
    val copyLabel = stringResource(Res.string.translate_title)
    val translator = LocalApp.current.translator
    val shown by translator.shown.collectAsStateWithLifecycle()
    val current = shown ?: return
    AppPopup(onDismissRequest = translator::dismiss) {
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(stringResource(Res.string.translate_title), style = MaterialTheme.typography.titleLarge)
            Text(
                current.original,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
            when (val state = current.state) {
                TranslationState.Working -> Box(
                    Modifier.fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
                is TranslationState.Done -> {
                    SelectionContainer {
                        Text(state.text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 16.dp))
                    }
                    Text(
                        state.from?.let { stringResource(Res.string.translate_from, it) }
                            ?: stringResource(Res.string.translate_on_phone),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        TextButton(onClick = {
                            platform.copyText(state.text, copyLabel)
                            platform.toast(Res.string.message_copied)
                        }) { Text(stringResource(Res.string.message_copy)) }
                    }
                }
                is TranslationState.Same -> Text(
                    stringResource(Res.string.translate_same, state.language),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                TranslationState.Failed -> Text(
                    stringResource(Res.string.translate_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        }
    }
}
