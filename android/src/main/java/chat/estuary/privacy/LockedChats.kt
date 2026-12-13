package chat.estuary.privacy

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import chat.estuary.EstuaryApplication
import chat.estuary.R
import chat.estuary.core.ChatRef

/** Asks for fingerprint, face or the screen lock, then runs [onSuccess]; explains if there's no screen lock. */
@Composable
fun rememberChatLockAuth(): (title: String, onSuccess: () -> Unit) -> Unit {
    val context = LocalContext.current
    val prompt = LocalLockPrompt.current
    val needsLock = stringResource(R.string.chat_lock_needs_screen_lock)
    return { title, onSuccess ->
        if (prompt == null || !prompt.canAuthenticate()) {
            Toast.makeText(context, needsLock, Toast.LENGTH_LONG).show()
        } else {
            prompt.authenticateFor(title, onSuccess)
        }
    }
}

/** "Lock chat" in a chat's long-press options; changing it asks for authentication. */
@Composable
fun LockChatOption(chat: ChatRef, onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val locked by app.chatLock.chats.collectAsState()
    val isLocked = ChatLock.key(chat) in locked
    val auth = rememberChatLockAuth()
    val title = stringResource(if (isLocked) R.string.chat_lock_prompt_unlock else R.string.chat_lock_prompt_lock)
    val toggle = {
        auth(title) {
            app.chatLock.setLocked(chat, !isLocked)
            onDone()
        }
    }
    ListItem(
        headlineContent = { Text(stringResource(R.string.chat_lock_option)) },
        supportingContent = { Text(stringResource(R.string.chat_lock_option_hint)) },
        leadingContent = { Icon(Icons.Default.Lock, contentDescription = null) },
        trailingContent = { Switch(checked = isLocked, onCheckedChange = { toggle() }) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable { toggle() },
    )
}

/** The "Locked chats" row at the top of the chat list; [open]: its chats show below it. */
@Composable
fun LockedChatsRow(count: Int, open: Boolean, onToggle: () -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(R.string.chat_lock_row)) },
        supportingContent = if (open) null else {
            { Text(stringResource(R.string.chat_lock_row_hint)) }
        },
        leadingContent = { Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = {
            Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, contentDescription = count.toString())
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onToggle),
    )
}

/**
 * Shows [content] (a chat's screen) unless [chat] is locked and the locked chats aren't unlocked:
 * then a lock screen that asks first. For chats opened from a notification, shortcut, link or
 * bubble.
 */
@Composable
fun LockedChatGate(chat: ChatRef, content: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val locked by app.chatLock.chats.collectAsState()
    val unlocked by app.chatLock.unlocked.collectAsState()
    if (ChatLock.key(chat) !in locked || unlocked) {
        content()
        return
    }
    val auth = rememberChatLockAuth()
    val title = stringResource(R.string.chat_lock_prompt_open)
    val ask = { auth(title) { app.chatLock.unlock() } }
    LaunchedEffect(chat) { ask() }
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize().padding(32.dp),
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.chat_lock_gate_title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Button(onClick = ask) { Text(stringResource(R.string.chat_lock_gate_unlock)) }
    }
}
