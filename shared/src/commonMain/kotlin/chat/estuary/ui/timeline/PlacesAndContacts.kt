package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import chat.estuary.platform.toast
import chat.estuary.app.LocalApp
import chat.estuary.platform.epochMillis
import chat.estuary.platform.rememberHere
import org.jetbrains.compose.resources.painterResource
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import chat.estuary.core.CoreException
import chat.estuary.core.CoreState
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.core.userMessage
import chat.estuary.notifications.ChatTarget
import chat.estuary.ui.common.InitialsAvatar
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt
import chat.estuary.ui.common.formatTime

/**
 * Shares where the user is, found with the platform's location service (no Google services):
 * the last known place at once, then a fresh fix. Optionally with the place's name.
 */
@Composable
fun ShareLocationDialog(
    onDismiss: () -> Unit,
    onSend: (latitude: Double, longitude: Double, name: String?) -> Unit,
    /** Matrix: share it live for a while instead (milliseconds). */
    onShareLive: ((Long) -> Unit)? = null,
) {
    val here = rememberHere()
    val location = here.location
    val failed = here.failed
    var name by remember { mutableStateOf("") }
    SheetDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(Res.drawable.ic_location), null) },
        title = { Text(stringResource(Res.string.location_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val here = location
                when {
                    here != null -> {
                        here.accuracy?.let { Text(stringResource(Res.string.location_accuracy, it.roundToInt())) }
                        Text(
                            coordinates(here.latitude, here.longitude),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    failed -> Text(stringResource(Res.string.location_failed))
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(Res.string.location_finding))
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(Res.string.location_name)) },
                    singleLine = true,
                )
                if (onShareLive != null) {
                    Text(
                        stringResource(Res.string.location_live),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15 to Res.string.location_live_15m, 60 to Res.string.location_live_1h, 480 to Res.string.location_live_8h)
                            .forEach { (minutes, label) ->
                                androidx.compose.material3.OutlinedButton(onClick = { onShareLive(minutes * 60_000L) }) {
                                    Text(stringResource(label))
                                }
                            }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = location != null, onClick = {
                location?.let { onSend(it.latitude, it.longitude, name.trim().ifEmpty { null }) }
            }) { Text(stringResource(Res.string.location_send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

/**
 * A shared place; tapping it opens it on Estuary's map ([onOpen], in a chat), or else in a maps
 * app (or OpenStreetMap in the browser).
 */
@Composable
fun LocationContent(body: MessageBody.Location, onOpen: (() -> Unit)? = null) {
    val platform = LocalApp.current.platform
    val lines = body.description?.lines()?.filter { it.isNotBlank() }.orEmpty()
    val mapPreviews = (LocalApp.current).prefs.prefs
        .collectAsStateWithLifecycle().value.mapPreviews
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        onClick = { onOpen?.invoke() ?: platform.openMap(body.latitude, body.longitude, lines.firstOrNull()) },
        modifier = Modifier.widthIn(min = 220.dp),
    ) {
        androidx.compose.foundation.layout.Column {
        if (mapPreviews) {
            MapPreview(body.latitude, body.longitude, Modifier.width(260.dp).height(140.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
            Icon(painterResource(Res.drawable.ic_location), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                body.liveUntilMs?.let { until ->
                    val now = epochMillis().toULong()
                    Text(
                        when {
                            until == 0uL -> stringResource(Res.string.location_live_phone)
                            until > now -> stringResource(Res.string.location_live_until, formatTime(until))
                            else -> stringResource(Res.string.location_live_ended)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (until == 0uL || until > now) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(lines.firstOrNull() ?: stringResource(Res.string.location_shared), style = MaterialTheme.typography.bodyLarge)
                lines.drop(1).joinToString(" ").takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium)
                }
                Text(
                    coordinates(body.latitude, body.longitude),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(if (onOpen != null) Res.string.location_view else Res.string.location_open),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        }
    }
}

/** Over a chat while the user's live location is shared there. */
@Composable
fun LiveShareBanner(untilMs: Long, onStop: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Icon(painterResource(Res.drawable.ic_location), null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(Res.string.location_sharing_until, formatTime(untilMs.toULong())),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onStop) { Text(stringResource(Res.string.live_location_stop)) }
        }
    }
}

/**
 * Shared contact cards: name and numbers, with Add to contacts, Call and, for numbers on
 * WhatsApp, Message (on a linked WhatsApp account).
 */
@Composable
fun ContactContent(body: MessageBody.Contact, accountId: String) {
    val platform = LocalApp.current.platform
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        body.contacts.forEach { card ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.widthIn(min = 220.dp),
            ) {
                Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        InitialsAvatar(card.name, card.phones.firstOrNull() ?: card.name, size = 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(card.name, style = MaterialTheme.typography.bodyLarge)
                            card.phones.forEach {
                                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Row {
                        val whatsApp = (app.core.state.value as? CoreState.Running)?.accounts.orEmpty().let { accounts ->
                            accounts.firstOrNull { it.id == accountId && it.network == NetworkKind.WHATS_APP }
                                ?: accounts.firstOrNull { it.network == NetworkKind.WHATS_APP }
                        }
                        val waId = card.whatsappIds.firstOrNull()
                        if (whatsApp != null && waId != null) {
                            TextButton(onClick = {
                                scope.launch {
                                    try {
                                        val chat = app.core.get().startChat(whatsApp.id, "+$waId")
                                        app.requestOpenChat(ChatTarget(chat.chat, chat.name, chat.isDirect))
                                    } catch (e: CoreException) {
                                        platform.toast(e.userMessage())
                                    }
                                }
                            }) { Text(stringResource(Res.string.contact_message)) }
                        }
                        card.phones.firstOrNull()?.let { phone ->
                            TextButton(onClick = { platform.dial(phone) }) { Text(stringResource(Res.string.contact_call)) }
                        }
                        TextButton(onClick = { platform.addToContacts(card.name, card.phones) }) { Text(stringResource(Res.string.contact_add)) }
                    }
                }
            }
        }
    }
}
