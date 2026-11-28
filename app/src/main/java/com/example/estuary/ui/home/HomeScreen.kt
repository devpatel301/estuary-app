package com.example.estuary.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.EstuaryCore
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.ui.common.coreViewModel
import com.example.estuary.ui.inbox.ChatsTab
import com.example.estuary.ui.inbox.InboxViewModel
import com.example.estuary.ui.create.ShareLinkSheet
import com.example.estuary.ui.search.SearchTab
import com.example.estuary.ui.spaces.SpacesTab

/**
 * The list pane of the app: Chats, Spaces and Search tabs under a floating tab bar, whose New
 * button offers starting a chat or adding an account.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    selectedChat: ChatRef?,
    onOpenChat: (ChatSummary) -> Unit,
    onOpenSpace: (ChatRef, String) -> Unit,
    onOpenSettings: () -> Unit,
    onRelinkWhatsApp: (accountId: String) -> Unit,
    onNewChat: () -> Unit,
    onCreateRoom: (isSpace: Boolean) -> Unit,
    onScanQr: () -> Unit,
    onRoomDirectory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val inbox = coreViewModel { InboxViewModel(it) }
    val inboxState by inbox.state.collectAsStateWithLifecycle()
    val core by produceState<EstuaryCore?>(null) { value = (context.applicationContext as EstuaryApplication).core.get() }
    var tab by rememberSaveable { mutableStateOf(HomeTab.Chats) }
    var showNew by rememberSaveable { mutableStateOf(false) }
    var showShare by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(inbox) { inbox.openChat.collect(onOpenChat) }
    LaunchedEffect(inbox) {
        inbox.messages.collect { snackbar.showSnackbar(it) }
    }
    // Back from another tab returns to Chats; from Chats it leaves the app.
    BackHandler(enabled = tab != HomeTab.Chats) { tab = HomeTab.Chats }

    Box(modifier.fillMaxSize()) {
        when (tab) {
            HomeTab.Chats -> ChatsTab(
                state = inboxState,
                selectedChat = selectedChat,
                onOpenChat = onOpenChat,
                onOpenSettings = onOpenSettings,
                onToggleFilter = inbox::toggleFilter,
                onClearFilters = inbox::clearFilters,
                onRespondToInvite = inbox::respondToInvite,
                onRelinkWhatsApp = onRelinkWhatsApp,
                bottomClearance = FloatingTabBarClearance,
                onLoadMore = inbox::loadMore,
                onSetFavourite = inbox::setFavourite,
                onSetLowPriority = inbox::setLowPriority,
                snackbarHostState = snackbar,
            )
            HomeTab.Spaces -> SpacesTab(
                onOpenSpace = onOpenSpace,
                bottomClearance = FloatingTabBarClearance,
            )
            HomeTab.Search -> SearchTab(
                selectedChat = selectedChat,
                onOpenChat = onOpenChat,
                bottomClearance = FloatingTabBarClearance,
            )
        }
        FloatingTabBar(
            selected = tab,
            onSelect = { tab = it },
            onNew = { showNew = true },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showNew) {
        ModalBottomSheet(onDismissRequest = { showNew = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Text(
                    stringResource(R.string.tab_new),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                val close = { action: () -> Unit -> { showNew = false; action() } }
                NewAction(Icons.Default.Create, stringResource(R.string.new_chat), stringResource(R.string.new_chat_summary), close(onNewChat))
                NewAction(Icons.Default.AddCircle, stringResource(R.string.new_room), stringResource(R.string.new_room_summary), close { onCreateRoom(false) })
                NewAction(Icons.Default.Add, stringResource(R.string.new_space), stringResource(R.string.new_space_summary), close { onCreateRoom(true) })
                NewAction(Icons.Default.Search, stringResource(R.string.room_directory), stringResource(R.string.room_directory_summary), close(onRoomDirectory))
                NewAction(ImageVector.vectorResource(R.drawable.ic_qr_scan), stringResource(R.string.scan_title), stringResource(R.string.scan_summary), close(onScanQr))
                NewAction(Icons.Default.Share, stringResource(R.string.share_title), stringResource(R.string.share_summary), close { showShare = true })
            }
        }
    }
    if (showShare) {
        ShareLinkSheet(core = core, accounts = inboxState.accounts, onDismiss = { showShare = false })
    }
}

@Composable
private fun NewAction(icon: ImageVector, title: String, summary: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp),
    )
}
