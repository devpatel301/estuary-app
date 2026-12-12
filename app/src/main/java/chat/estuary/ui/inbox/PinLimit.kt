package chat.estuary.ui.inbox

import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatSummary
import chat.estuary.core.InboxQuery
import chat.estuary.core.NetworkKind
import chat.estuary.core.inboxFlow
import chat.estuary.ui.common.SheetDialog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** How many pinned chats WhatsApp's apps show; pins past that only show in Estuary. */
private const val WHATSAPP_PINS = 3

/**
 * [onSetFavourite], but pinning a WhatsApp chat when its account already has [WHATSAPP_PINS]
 * pinned asks first: the pin syncs to WhatsApp, whose apps show only the latest three.
 */
@Composable
fun rememberPinWithLimit(onSetFavourite: (ChatSummary, Boolean) -> Unit): (ChatSummary, Boolean) -> Unit {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    val apply by rememberUpdatedState(onSetFavourite)
    var asking by remember { mutableStateOf<Pair<ChatSummary, UInt>?>(null) }

    asking?.let { (chat, pinned) ->
        SheetDialog(
            onDismissRequest = { asking = null },
            icon = { Icon(painterResource(R.drawable.ic_pin), null) },
            title = { Text(stringResource(R.string.pin_limit_title)) },
            text = { Text(stringResource(R.string.pin_limit_text, pinned.toInt())) },
            confirmButton = {
                TextButton(onClick = {
                    asking = null
                    apply(chat, true)
                }) { Text(stringResource(R.string.pin_limit_pin)) }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }

    return remember {
        { chat, on ->
            if (!on || chat.isFavourite || chat.chat.network != NetworkKind.WHATS_APP) {
                apply(chat, on)
            } else {
                scope.launch {
                    val pinned = runCatching {
                        app.core.get()
                            .inboxFlow(InboxQuery(accountId = chat.chat.accountId, favouritesOnly = true), limit = 1)
                            .first().total
                    }.getOrDefault(0u)
                    if (pinned >= WHATSAPP_PINS.toUInt()) asking = chat to pinned else apply(chat, true)
                }
            }
        }
    }
}
