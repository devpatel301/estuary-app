package chat.estuary.ui.timeline

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import chat.estuary.app.LocalApp
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import chat.estuary.platform.fileDropTarget
import chat.estuary.resources.Res
import chat.estuary.resources.drop_to_send
import org.jetbrains.compose.resources.stringResource

/**
 * Files dropped on the chat go to [onFiles] (the same screen as attaching them); while they're
 * held over it, it's tinted and framed with "Drop to send".
 */
@Composable
fun Modifier.dropToSend(onFiles: (List<String>) -> Unit): Modifier {
    var hovering by remember { mutableStateOf(false) }
    val measurer = rememberTextMeasurer()
    val label = stringResource(Res.string.drop_to_send)
    val accent = MaterialTheme.colorScheme.primary
    val style = MaterialTheme.typography.headlineSmall.copy(color = accent)
    return fileDropTarget(onHover = { hovering = it }, onFiles = onFiles)
        .drawWithContent {
            drawContent()
            if (!hovering) return@drawWithContent
            drawRect(accent.copy(alpha = 0.12f))
            val inset = 8.dp.toPx()
            drawRect(
                accent,
                topLeft = Offset(inset, inset),
                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                style = Stroke(width = 3.dp.toPx()),
            )
            val text = measurer.measure(label, style)
            drawText(text, topLeft = Offset((size.width - text.size.width) / 2, (size.height - text.size.height) / 2))
        }
}

/**
 * Pasting (Ctrl+V, ⌘V, Shift+Insert) files or a copied picture into the composer sends them like
 * attached ones ([onFiles]); text pastes as usual.
 */
@Composable
fun Modifier.pasteFiles(onFiles: (List<String>) -> Unit): Modifier {
    val platform = LocalApp.current.platform
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(onFiles)
    return onPreviewKeyEvent { event ->
        val paste = ((event.isCtrlPressed || event.isMetaPressed) && event.key == Key.V) ||
            (event.isShiftPressed && event.key == Key.Insert)
        if (!paste || !platform.clipboardHasFiles()) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) {
            scope.launch { platform.clipboardFiles().takeIf { it.isNotEmpty() }?.let { current(it) } }
        }
        true
    }
}
