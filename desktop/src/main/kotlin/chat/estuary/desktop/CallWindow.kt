package chat.estuary.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import chat.estuary.app.LocalApp
import chat.estuary.calls.CallPhase
import chat.estuary.calls.CallScreen
import chat.estuary.calls.ScreenSharePicker
import chat.estuary.core.ScreenShareSource
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import chat.estuary.platform.ToastHost
import chat.estuary.ui.theme.EstuaryTheme
import kotlinx.coroutines.delay

/**
 * The call, in a window of its own beside Estuary's (so chats stay usable during it): open while
 * there's a call; closing it hangs up. Once over it shows how it ended for a moment, then closes.
 */
@Composable
internal fun CallWindow(app: DesktopApp, icon: Painter) {
    val call by app.calls.state.collectAsState()
    val state = call ?: return
    val phase = state.phase
    LaunchedEffect(phase) {
        if (phase is CallPhase.Ended) {
            // Long enough to read why, when it says.
            delay(if (phase.message != null) 3_000 else 800)
            app.calls.dismissEnded()
        }
    }
    Window(
        onCloseRequest = { if (phase is CallPhase.Ended) app.calls.dismissEnded() else app.calls.hangUp() },
        state = rememberWindowState(size = DpSize(720.dp, 560.dp)),
        title = state.name,
        icon = icon,
    ) {
        window.minimumSize = java.awt.Dimension(360, 420)
        CompositionLocalProvider(LocalApp provides app) {
            EstuaryTheme {
                WindowFrameColors()
                ToastHost(app.platform.toasts) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                        // Sharing asks what first (a screen or a window).
                        var picking by remember { mutableStateOf<List<ScreenShareSource>?>(null) }
                        val scope = rememberCoroutineScope()
                        CallScreen(
                            state,
                            app.calls,
                            small = false,
                            onShareScreen = { on ->
                                if (on) scope.launch { picking = app.calls.screenSources() } else app.calls.shareScreen(null)
                            },
                            onCamera = app.calls::setCamera,
                        )
                        picking?.let { sources ->
                            ScreenSharePicker(
                                sources,
                                onPick = { source ->
                                    picking = null
                                    app.calls.shareScreen(source)
                                },
                                onDismiss = { picking = null },
                            )
                        }
                    }
                }
            }
        }
    }
}
