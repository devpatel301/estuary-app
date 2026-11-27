package com.example.estuary.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.example.estuary.R
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.ui.diagnostics.CoreDiagnosticsScreen
import com.example.estuary.ui.inbox.InboxScreen
import com.example.estuary.ui.settings.SettingsScreen
import com.example.estuary.ui.timeline.TimelineScreen

/** Destinations of the signed-in app. */
sealed interface Route {
    data object Inbox : Route
    data class Chat(val chat: ChatRef, val name: String, val isDirect: Boolean) : Route
    data object Settings : Route
    data object Diagnostics : Route
}

/** The back stack. Kept in a ViewModel so it survives configuration changes. */
class NavViewModel : ViewModel() {
    val backStack = mutableStateListOf<Route>(Route.Inbox)

    /** Opening another chat replaces the open one instead of stacking chats. */
    fun openChat(chat: ChatSummary) {
        val route = Route.Chat(chat.chat, chat.name, chat.isDirect)
        if (backStack.lastOrNull() is Route.Chat) {
            backStack[backStack.lastIndex] = route
        } else {
            backStack.add(route)
        }
    }

    fun push(route: Route) {
        backStack.add(route)
    }

    fun pop() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }
}

/**
 * Inbox (list pane) + chat (detail pane): side by side on large screens and unfolded foldables,
 * one at a time on phones, with predictive back between them.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun MainNavigation(accountKey: String, modifier: Modifier = Modifier) {
    val nav: NavViewModel = viewModel(key = "nav:$accountKey")
    val listDetail = rememberListDetailSceneStrategy<Route>()
    val selectedChat = (nav.backStack.lastOrNull { it is Route.Chat } as Route.Chat?)?.chat

    NavDisplay(
        backStack = nav.backStack,
        onBack = nav::pop,
        sceneStrategies = listOf(listDetail),
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        modifier = modifier,
        entryProvider = entryProvider {
            entry<Route.Inbox>(
                metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NoChatSelected() }),
            ) {
                InboxScreen(
                    selectedChat = selectedChat,
                    onOpenChat = nav::openChat,
                    onOpenSettings = { nav.push(Route.Settings) },
                )
            }
            entry<Route.Chat>(metadata = ListDetailSceneStrategy.detailPane()) { route ->
                TimelineScreen(
                    chat = route.chat,
                    name = route.name,
                    isDirect = route.isDirect,
                    onBack = nav::pop,
                )
            }
            entry<Route.Settings> {
                SettingsScreen(onBack = nav::pop, onOpenDiagnostics = { nav.push(Route.Diagnostics) })
            }
            entry<Route.Diagnostics> {
                CoreDiagnosticsScreen(onBack = nav::pop)
            }
        },
    )
}

@Composable
private fun NoChatSelected() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.inbox_no_selection),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
