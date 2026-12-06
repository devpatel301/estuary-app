package chat.estuary.ui.timeline

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.calls.Calls
import chat.estuary.core.ChatRef
import chat.estuary.core.NetworkKind
import chat.estuary.core.callStateFlow
import chat.estuary.prefs.WhatsAppCallMode
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The chat's call button, in its top bar: "Join" while a Matrix call is going on in it; else a
 * call button that asks voice or video in direct chats called in Estuary, and calls at once
 * otherwise (WhatsApp calls handed over: straight to the WhatsApp or phone app).
 */
@Composable
fun CallButton(chat: ChatRef, name: String, isDirect: Boolean) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
    // Read so the button follows the Matrix calls switch.
    val prefs by app.prefs.prefs.collectAsStateWithLifecycle()
    if (!Calls.canCall(app, chat, isDirect)) return
    val ongoing = rememberOngoingCall(chat)
    var menu by remember { mutableStateOf(false) }
    val start = { video: Boolean -> Calls.start(app, context, chat, name, isDirect, video) }
    if (ongoing) {
        // Joins with the camera off; it can be turned on in the call.
        FilledTonalButton(
            onClick = { start(false) },
            contentPadding = PaddingValues(horizontal = 12.dp),
            colors = ButtonDefaults.filledTonalButtonColors(),
        ) {
            Icon(painterResource(R.drawable.ic_call), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.call_join))
        }
        return
    }
    // Voice or video in direct chats called in Estuary; WhatsApp calls handed over go straight to
    // WhatsApp (or the phone app), which decides the rest.
    val inEstuary = chat.network == NetworkKind.MATRIX || prefs.whatsAppCalls == WhatsAppCallMode.Estuary
    val choose = isDirect && inEstuary
    Box {
        IconButton(onClick = { if (choose) menu = true else start(false) }) {
            Icon(painterResource(R.drawable.ic_call), stringResource(R.string.call_action))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.call_voice)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_call), contentDescription = null) },
                onClick = {
                    menu = false
                    start(false)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.call_video)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_videocam), contentDescription = null) },
                onClick = {
                    menu = false
                    start(true)
                },
            )
        }
    }
}

/** Whether a call is going on in [chat] (Matrix rooms; always `false` for WhatsApp). */
@Composable
fun rememberOngoingCall(chat: ChatRef): Boolean {
    if (chat.network != NetworkKind.MATRIX) return false
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val flow = remember(chat) {
        flow { emitAll(app.core.get().callStateFlow(chat)) }.catch { emit(false) }
    }
    val ongoing by flow.collectAsStateWithLifecycle(initialValue = false)
    return ongoing
}
