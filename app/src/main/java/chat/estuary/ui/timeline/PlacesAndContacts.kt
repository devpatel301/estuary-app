package chat.estuary.ui.timeline

import chat.estuary.ui.common.SheetDialog
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.CancellationSignal
import android.provider.ContactsContract
import android.widget.Toast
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ContactCard
import chat.estuary.core.CoreException
import chat.estuary.core.CoreState
import chat.estuary.core.MessageBody
import chat.estuary.core.NetworkKind
import chat.estuary.core.userMessage
import chat.estuary.notifications.ChatTarget
import chat.estuary.ui.common.InitialsAvatar
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt
import chat.estuary.ui.common.formatTime

/**
 * Shares where the user is, found with the platform's location service (no Google services):
 * the last known place at once, then a fresh fix. Optionally with the place's name.
 */
@SuppressLint("MissingPermission") // Asked for before this opens.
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
        icon = { Icon(painterResource(R.drawable.ic_location), null) },
        title = { Text(stringResource(R.string.location_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val here = location
                when {
                    here != null -> {
                        if (here.hasAccuracy()) Text(stringResource(R.string.location_accuracy, here.accuracy.roundToInt()))
                        Text(
                            coordinates(here.latitude, here.longitude),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    failed -> Text(stringResource(R.string.location_failed))
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.location_finding))
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.location_name)) },
                    singleLine = true,
                )
                if (onShareLive != null) {
                    Text(
                        stringResource(R.string.location_live),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15 to R.string.location_live_15m, 60 to R.string.location_live_1h, 480 to R.string.location_live_8h)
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
            }) { Text(stringResource(R.string.location_send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Where the phone is, as [rememberHere] finds it. */
@androidx.compose.runtime.Stable
class Here {
    /** The last known place at first, then a fresh fix. */
    var location by mutableStateOf<Location?>(null)
        internal set

    /** No place could be found (location off, or no provider). */
    var failed by mutableStateOf(false)
        internal set
}

/**
 * Finds where the phone is with the platform's location service (no Google services): the last
 * known place at once, then a fresh fix. Location permission must be granted already.
 */
@SuppressLint("MissingPermission")
@Composable
fun rememberHere(): Here {
    val context = LocalContext.current
    val here = remember { Here() }
    DisposableEffect(Unit) {
        val cancel = CancellationSignal()
        val manager = context.getSystemService(LocationManager::class.java)
        if (manager == null) {
            here.failed = true
        } else {
            val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { manager.hasProvider(it) && manager.isProviderEnabled(it) }
            here.location = providers
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .maxByOrNull { it.time }
            val provider = providers.firstOrNull()
            if (provider == null) {
                here.failed = here.location == null
            } else {
                runCatching {
                    manager.getCurrentLocation(provider, cancel, context.mainExecutor) { fresh ->
                        if (fresh != null) here.location = fresh else if (here.location == null) here.failed = true
                    }
                }.onFailure { if (here.location == null) here.failed = true }
            }
        }
        onDispose { cancel.cancel() }
    }
    return here
}

internal fun coordinates(latitude: Double, longitude: Double) = "%.5f, %.5f".format(Locale.ROOT, latitude, longitude)

/**
 * A shared place; tapping it opens it on Estuary's map ([onOpen], in a chat), or else in a maps
 * app (or OpenStreetMap in the browser).
 */
@Composable
fun LocationContent(body: MessageBody.Location, onOpen: (() -> Unit)? = null) {
    val context = LocalContext.current
    val lines = body.description?.lines()?.filter { it.isNotBlank() }.orEmpty()
    val mapPreviews = (context.applicationContext as chat.estuary.EstuaryApplication).prefs.prefs
        .collectAsStateWithLifecycle().value.mapPreviews
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        onClick = { onOpen?.invoke() ?: openInMaps(context, body.latitude, body.longitude, lines.firstOrNull()) },
        modifier = Modifier.widthIn(min = 220.dp),
    ) {
        androidx.compose.foundation.layout.Column {
        if (mapPreviews) {
            MapPreview(body.latitude, body.longitude, Modifier.width(260.dp).height(140.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
            Icon(painterResource(R.drawable.ic_location), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                body.liveUntilMs?.let { until ->
                    val now = System.currentTimeMillis().toULong()
                    Text(
                        when {
                            until == 0uL -> stringResource(R.string.location_live_phone)
                            until > now -> stringResource(R.string.location_live_until, formatTime(until))
                            else -> stringResource(R.string.location_live_ended)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (until == 0uL || until > now) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(lines.firstOrNull() ?: stringResource(R.string.location_shared), style = MaterialTheme.typography.bodyLarge)
                lines.drop(1).joinToString(" ").takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium)
                }
                Text(
                    coordinates(body.latitude, body.longitude),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(if (onOpen != null) R.string.location_view else R.string.location_open),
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
            Icon(painterResource(R.drawable.ic_location), null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.location_sharing_until, formatTime(untilMs.toULong())),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onStop) { Text(stringResource(R.string.live_location_stop)) }
        }
    }
}

private fun openInMaps(context: Context, latitude: Double, longitude: Double, label: String?) {
    val name = label?.let { "(" + Uri.encode(it) + ")" }.orEmpty()
    val geo = Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude$name")
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, geo))
    } catch (_: ActivityNotFoundException) {
        val web = Uri.parse("https://www.openstreetmap.org/?mlat=$latitude&mlon=$longitude#map=16/$latitude/$longitude")
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, web)) }
    }
}

/**
 * Shared contact cards: name and numbers, with Add to contacts, Call and, for numbers on
 * WhatsApp, Message (on a linked WhatsApp account).
 */
@Composable
fun ContactContent(body: MessageBody.Contact, accountId: String) {
    val context = LocalContext.current
    val app = context.applicationContext as EstuaryApplication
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
                                        Toast.makeText(context, e.userMessage(), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }) { Text(stringResource(R.string.contact_message)) }
                        }
                        card.phones.firstOrNull()?.let { phone ->
                            TextButton(onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(phone)))) }
                            }) { Text(stringResource(R.string.contact_call)) }
                        }
                        TextButton(onClick = { addToContacts(context, card) }) { Text(stringResource(R.string.contact_add)) }
                    }
                }
            }
        }
    }
}

private fun addToContacts(context: Context, card: ContactCard) {
    val intent = Intent(ContactsContract.Intents.Insert.ACTION)
        .setType(ContactsContract.RawContacts.CONTENT_TYPE)
        .putExtra(ContactsContract.Intents.Insert.NAME, card.name)
    card.phones.getOrNull(0)?.let { intent.putExtra(ContactsContract.Intents.Insert.PHONE, it) }
    card.phones.getOrNull(1)?.let { intent.putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, it) }
    card.phones.getOrNull(2)?.let { intent.putExtra(ContactsContract.Intents.Insert.TERTIARY_PHONE, it) }
    runCatching { context.startActivity(intent) }
}

/**
 * Reads the phone number picked in the contacts app (the picker grants access to just that
 * entry, so no contacts permission is needed): its contact's name and the number.
 */
fun readPickedPhone(context: Context, uri: Uri): Pair<String, String>? = runCatching {
    context.contentResolver.query(
        uri,
        arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
        null,
        null,
        null,
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val number = cursor.getString(1)?.trim().orEmpty()
        if (number.isEmpty()) return@use null
        (cursor.getString(0)?.trim().orEmpty()) to number
    }
}.getOrNull()
