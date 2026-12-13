package chat.estuary.platform

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

// The desktop: a layer over the whole window, closed with Escape or a click outside the picture.

@Composable
actual fun FullScreenDialog(onDismissRequest: () -> Unit, systemBarsShown: Boolean, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        content()
    }
}

@Composable
actual fun viewerInsets(): WindowInsets = WindowInsets(0.dp)

@Composable
actual fun rememberChangingConfiguration(): () -> Boolean = { false }
