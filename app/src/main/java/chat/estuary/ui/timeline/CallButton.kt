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
import chat.estuary.prefs.WhatsAppCallOption
import chat.estuary.ui.settings.whatsAppCallOptionLabel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The chat's call button, in its top bar: "Join" while a Matrix call is going on in it; else a
 * call button that asks voice or video in direct chats called in Estuary (and WhatsApp groups),
 * and calls at once otherwise (WhatsApp calls handed over: straight to the WhatsApp or phone app).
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
    if (chat.network == NetworkKind.WHATS_APP) {
        WhatsAppCallButton(app, chat, name, isDirect, prefs.whatsAppCallOptions)
        return
    }
    // Matrix: voice or video in direct chats; a room's call starts with the camera off.
    val choose = isDirect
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

/**
 * A WhatsApp chat's call button: the user's one way to call at once, or a menu of the ways they
 * picked (Settings › Preferences › Calls). A group is never called by phone.
 */
@Composable
private fun WhatsAppCallButton(
    app: EstuaryApplication,
    chat: ChatRef,
    name: String,
    isDirect: Boolean,
    options: Set<WhatsAppCallOption>,
) {
    val context = LocalContext.current
    val offered = WhatsAppCallOption.entries.filter { it in options && (isDirect || it != WhatsAppCallOption.Phone) }
    if (offered.isEmpty()) return
    val call = { option: WhatsAppCallOption -> Calls.startWhatsApp(app, context, chat, name, isDirect, option) }
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { if (offered.size == 1) call(offered.single()) else menu = true }) {
            val only = offered.singleOrNull()
            Icon(
                painterResource(if (only == WhatsAppCallOption.Video) R.drawable.ic_videocam else R.drawable.ic_call),
                stringResource(only?.let(::whatsAppCallOptionLabel) ?: R.string.call_action),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            offered.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(whatsAppCallOptionLabel(option))) },
                    leadingIcon = {
                        Icon(
                            painterResource(
                                when (option) {
                                    WhatsAppCallOption.Voice -> R.drawable.ic_call
                                    WhatsAppCallOption.Video -> R.drawable.ic_videocam
                                    WhatsAppCallOption.WhatsApp -> R.drawable.ic_network_whatsapp
                                    WhatsAppCallOption.Phone -> R.drawable.ic_dialpad
                                },
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    onClick = {
                        menu = false
                        call(option)
                    },
                )
            }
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
