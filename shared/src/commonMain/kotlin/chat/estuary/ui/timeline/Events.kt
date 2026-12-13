package chat.estuary.ui.timeline

import chat.estuary.app.LocalApp
import chat.estuary.platform.Platform
import chat.estuary.platform.localDateTimeRangeText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import org.jetbrains.compose.resources.painterResource
import chat.estuary.resources.*
import chat.estuary.ui.common.SheetDialog
import chat.estuary.ui.common.AppPopup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.estuary.core.ChatEvent
import chat.estuary.core.CoreException
import chat.estuary.core.EventInfo
import chat.estuary.core.EventResponse
import chat.estuary.core.NewEvent
import chat.estuary.core.Reactor
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.common.PickDateTime
import chat.estuary.core.userMessage
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** When an event is: "Fri, 12 Dec, 18:30 – 20:30". */
fun eventTime(event: EventInfo): String? {
    val start = event.startsAtMs?.toLong() ?: return null
    val end = event.endsAtMs?.toLong()?.takeIf { it > start } ?: start
    return localDateTimeRangeText(start, end)
}

/** An event in a chat: what, when, where, and going / maybe / can't go. */
@Composable
fun EventCard(event: EventInfo, accountId: String, onRespond: (EventResponse) -> Unit) {
    val platform = LocalApp.current.platform
    val colors = MaterialTheme.colorScheme
    var showWho by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(min = 240.dp).padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(Res.drawable.ic_schedule), null, tint = colors.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                event.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                textDecoration = if (event.canceled) TextDecoration.LineThrough else null,
            )
        }
        if (event.canceled) {
            Text(stringResource(Res.string.event_canceled), color = colors.error, style = MaterialTheme.typography.labelMedium)
        }
        eventTime(event)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp)) }
        event.place?.let { place ->
            Text(
                "📍 $place",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.primary,
                modifier = Modifier.padding(top = 2.dp).clickable { platform.openMap(event.latitude, event.longitude, event.place) },
            )
        }
        event.joinLink?.let { link ->
            Text(
                link,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp).clickable { platform.openLink(link) },
            )
        }
        event.description?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
        if (event.isInvite) {
            // WhatsApp keeps this event's answers outside the chat: they're given in WhatsApp.
            val chat = LocalBubbleExtras.current?.chat
            if (chat != null && !event.canceled) {
                val app = LocalApp.current
                OutlinedButton(
                    onClick = {
                        app.calls.openInWhatsApp(chat)
                    },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text(stringResource(Res.string.event_answer_in_whatsapp)) }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
            listOf(
                Triple(EventResponse.GOING, Res.string.event_going, event.going.size),
                Triple(EventResponse.MAYBE, Res.string.event_maybe, event.maybe.size),
                Triple(EventResponse.NOT_GOING, Res.string.event_not_going, event.notGoing.size),
            ).forEach { (response, label, count) ->
                FilterChip(
                    selected = event.ownResponse == response,
                    enabled = event.canRespond,
                    onClick = { if (event.ownResponse != response) onRespond(response) },
                    label = { Text(if (count > 0) "${stringResource(label)} $count" else stringResource(label)) },
                )
            }
        }
        Row {
            if (event.going.size + event.maybe.size + event.notGoing.size > 0) {
                TextButton(onClick = { showWho = true }) { Text(stringResource(Res.string.event_who)) }
            }
            if (event.startsAtMs != null && !event.canceled) {
                TextButton(onClick = { addToCalendar(platform, event) }) { Text(stringResource(Res.string.event_add_calendar)) }
            }
        }
    }
    if (showWho) EventAnswersSheet(event, accountId) { showWho = false }
}

/** Who answered an event, by answer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EventAnswersSheet(event: EventInfo, accountId: String, onDismiss: () -> Unit) {
    AppPopup(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp).verticalScroll(rememberScrollState())) {
            listOf(
                Res.string.event_going to event.going,
                Res.string.event_maybe to event.maybe,
                Res.string.event_not_going to event.notGoing,
            ).filter { it.second.isNotEmpty() }.forEach { (label, people) ->
                Text(
                    "${stringResource(label)} · ${people.size}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                people.forEach { person: Reactor ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                        InitialsAvatar(person.name, person.userId, size = 36.dp, avatarUrl = person.avatarUrl, accountId = accountId)
                        Spacer(Modifier.width(12.dp))
                        Text(person.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Hands the event to the calendar app, to add. */
private fun addToCalendar(platform: Platform, event: EventInfo) {
    val start = event.startsAtMs?.toLong() ?: return
    platform.addToCalendar(
        title = event.name,
        startMs = start,
        endMs = event.endsAtMs?.toLong(),
        place = event.place,
        details = listOfNotNull(event.description, event.joinLink).joinToString("\n\n").takeIf { it.isNotBlank() },
    )
}

/** Sets up an event: a name and a start; an end, place, link and details if wanted. */
@Composable
fun CreateEventDialog(onDismiss: () -> Unit, onCreate: (NewEvent) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var place by rememberSaveable { mutableStateOf("") }
    var link by rememberSaveable { mutableStateOf("") }
    var startsAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var endsAt by rememberSaveable { mutableStateOf<Long?>(null) }
    // Which time is being picked: the start, or the end.
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val endsBeforeStart = startsAt != null && endsAt != null && endsAt!! < startsAt!!
    SheetDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.event_new)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(Res.string.event_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(startsAt?.let { stringResource(Res.string.event_starts, scheduledTime(it)) } ?: stringResource(Res.string.event_pick_start))
                }
                OutlinedButton(onClick = { picking = false }, enabled = startsAt != null, modifier = Modifier.fillMaxWidth()) {
                    Text(endsAt?.let { stringResource(Res.string.event_ends, scheduledTime(it)) } ?: stringResource(Res.string.event_pick_end))
                }
                if (endsBeforeStart) {
                    Text(stringResource(Res.string.event_ends_early), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(place, { place = it }, label = { Text(stringResource(Res.string.event_place)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(link, { link = it }, label = { Text(stringResource(Res.string.event_link)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(description, { description = it }, label = { Text(stringResource(Res.string.event_description)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && startsAt != null && !endsBeforeStart,
                onClick = {
                    onCreate(
                        NewEvent(
                            name = name.trim(),
                            description = description.trim().ifEmpty { null },
                            startsAtMs = startsAt!!.toULong(),
                            endsAtMs = endsAt?.toULong(),
                            place = place.trim().ifEmpty { null },
                            joinLink = link.trim().ifEmpty { null },
                        ),
                    )
                },
            ) { Text(stringResource(Res.string.event_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
    picking?.let { start ->
        PickDateTime(
            title = stringResource(if (start) Res.string.event_pick_start else Res.string.event_pick_end),
            onPicked = { at ->
                if (start) startsAt = at else endsAt = at
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

/** Every upcoming event in the user's chats, soonest first; tap one to see it in its chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsScreen(onBack: () -> Unit, onOpen: (ChatEvent) -> Unit) {
    val app = LocalApp.current
    var events by remember { mutableStateOf<List<ChatEvent>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            events = app.core.get().upcomingEvents()
        } catch (e: CoreException) {
            error = e.userMessage()
            events = emptyList()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.events_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) }
                },
            )
        },
    ) { padding ->
        val list = events
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(error ?: stringResource(Res.string.events_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                items(list, key = { "${it.chat.accountId}:${it.chat.id}:${it.eventId}" }) { item ->
                    ListItem(
                        headlineContent = { Text(item.event.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Column {
                                eventTime(item.event)?.let { Text(it) }
                                Text(
                                    listOfNotNull(item.chatName, item.event.place).joinToString(" · "),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        leadingContent = { Icon(painterResource(Res.drawable.ic_schedule), null, tint = MaterialTheme.colorScheme.primary) },
                        trailingContent = {
                            item.event.ownResponse?.let { response ->
                                Text(
                                    stringResource(
                                        when (response) {
                                            EventResponse.GOING -> Res.string.event_going
                                            EventResponse.MAYBE -> Res.string.event_maybe
                                            EventResponse.NOT_GOING -> Res.string.event_not_going
                                        },
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        modifier = Modifier.clickable { onOpen(item) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
