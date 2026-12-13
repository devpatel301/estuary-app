package chat.estuary.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import chat.estuary.app.LocalApp
import chat.estuary.calls.IncomingCallScreen
import chat.estuary.calls.incomingCallText
import chat.estuary.ui.theme.EstuaryTheme

/**
 * A call ringing here: a small window over the others with Answer and Decline, and the ring
 * tone, while [DesktopApp.ringer] has a call (the oldest shows). Closing it stops ringing here
 * without declining.
 */
@Composable
internal fun RingingWindow(app: DesktopApp, icon: Painter) {
    val ringing by app.ringer.ringing.collectAsState()
    val call = ringing.firstOrNull()
    DisposableEffect(call != null) {
        if (call != null) RingTone.start()
        onDispose { RingTone.stop() }
    }
    if (call == null) return
    Window(
        onCloseRequest = { app.ringer.silence(call) },
        state = rememberWindowState(size = DpSize(380.dp, 560.dp), position = WindowPosition(androidx.compose.ui.Alignment.Center)),
        title = call.chatName,
        icon = icon,
        alwaysOnTop = true,
        resizable = false,
    ) {
        LaunchedEffect(call.chat) { window.toFront() }
        CompositionLocalProvider(LocalApp provides app) {
            EstuaryTheme {
                WindowFrameColors()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                    IncomingCallScreen(
                        call.chat,
                        call.chatName,
                        incomingCallText(call),
                        onAnswer = { app.ringer.answer(call) },
                        onDecline = { app.ringer.decline(call) },
                    )
                }
            }
        }
    }
}
