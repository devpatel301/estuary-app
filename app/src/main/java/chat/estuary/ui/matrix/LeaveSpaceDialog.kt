package chat.estuary.ui.matrix

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef
import chat.estuary.core.CoreException
import chat.estuary.core.SpaceLeaveRoom
import chat.estuary.core.userMessage
import chat.estuary.ui.common.InitialsAvatar
import kotlinx.coroutines.launch

/**
 * Leaving Matrix space [space]: the space only, or the space and the rooms in it that the user
 * is in, picked from a list (rooms in no other space of the user's are preselected).
 * [onLeft] runs once it has been left.
 */
@Composable
fun LeaveSpaceDialog(space: ChatRef, name: String, onDismiss: () -> Unit, onLeft: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val scope = rememberCoroutineScope()
    var rooms by remember { mutableStateOf<List<SpaceLeaveRoom>?>(null) }
    var withRooms by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<String>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(space) {
        rooms = try {
            app.core.get().matrixSpaceLeaveRooms(space).also { list ->
                chosen.clear()
                chosen.addAll(list.filter { it.onlyInThisSpace }.map { it.chat.id })
            }
        } catch (e: CoreException) {
            error = e.userMessage()
            emptyList()
        }
    }
    val leave = {
        busy = true
        error = null
        scope.launch {
            try {
                app.core.get().matrixLeaveSpace(space, if (withRooms) chosen.toList() else emptyList())
                onLeft()
            } catch (e: CoreException) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
        Unit
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.matrix_leave_space_title, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val list = rooms
                when {
                    list == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    list.isEmpty() -> Text(stringResource(R.string.matrix_leave_space_no_rooms))
                    else -> {
                        Option(stringResource(R.string.matrix_leave_space_only), selected = !withRooms, enabled = !busy) { withRooms = false }
                        Option(stringResource(R.string.matrix_leave_space_and_rooms), selected = withRooms, enabled = !busy) { withRooms = true }
                        if (withRooms) {
                            Text(
                                stringResource(R.string.matrix_leave_space_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                                items(list, key = { it.chat.id }) { room ->
                                    val selected = room.chat.id in chosen
                                    RoomRow(room, selected, enabled = !busy) {
                                        if (selected) chosen.remove(room.chat.id) else chosen.add(room.chat.id)
                                    }
                                }
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = leave, enabled = !busy && rooms != null) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.matrix_leave_space_confirm), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun Option(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick),
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Text(label, modifier = Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun RoomRow(room: SpaceLeaveRoom, selected: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onToggle)
            .padding(vertical = 4.dp),
    ) {
        Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        InitialsAvatar(room.name, room.chat.id, size = 32.dp, avatarUrl = room.avatarUrl, accountId = room.chat.accountId)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(room.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val notes = buildList {
                if (room.isSpace) add(stringResource(R.string.matrix_leave_space_subspace))
                if (!room.onlyInThisSpace) add(stringResource(R.string.matrix_leave_space_in_other))
                if (room.isLastAdmin) add(stringResource(R.string.matrix_leave_space_last_admin))
            }
            if (notes.isNotEmpty()) {
                Text(
                    notes.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (room.isLastAdmin) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
