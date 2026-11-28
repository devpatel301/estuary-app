package com.example.estuary.ui.navigation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.example.estuary.EstuaryApplication
import com.example.estuary.R
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.ui.accounts.AddAccountScreen
import com.example.estuary.ui.diagnostics.CoreDiagnosticsScreen
import com.example.estuary.ui.create.CreateRoomScreen
import com.example.estuary.ui.create.NewChatScreen
import com.example.estuary.ui.create.RoomDirectoryScreen
import com.example.estuary.ui.create.ScanQrScreen
import com.example.estuary.ui.home.HomeScreen
import com.example.estuary.ui.security.IncomingVerificationPrompt
import com.example.estuary.ui.security.SecurityScreen
import com.example.estuary.ui.settings.AppearanceScreen
import com.example.estuary.ui.login.LoginScreen
import com.example.estuary.ui.settings.SettingsScreen
import com.example.estuary.ui.spaces.SpaceScreen
import com.example.estuary.ui.timeline.TimelineScreen
import com.example.estuary.ui.whatsapp.WhatsAppLinkScreen
import kotlinx.coroutines.flow.filterNotNull

/** Destinations of the app. */
sealed interface Route {
    /** Chats, Spaces and Search tabs. */
    data object Home : Route

    /** The chats of one space. */
    data class Space(val space: ChatRef, val name: String) : Route

    data object NewChat : Route

    data object Appearance : Route

    /** Verification and recovery of a Matrix account's device. */
    data class MatrixSecurity(val accountId: String) : Route

    data class CreateRoom(val isSpace: Boolean) : Route

    data object RoomDirectory : Route

    data object ScanQr : Route
    data class Chat(val chat: ChatRef, val name: String, val isDirect: Boolean) : Route
    data object Settings : Route
    data object Diagnostics : Route

    /** Choose which kind of account to add. */
    data object AddAccount : Route
    data object MatrixLogin : Route

    /** Link a new WhatsApp account, or relink [relinkAccountId] after the phone unlinked it. */
    data class WhatsAppLink(val relinkAccountId: String? = null) : Route
}

/** A back stack. Kept in a ViewModel so it survives configuration changes. */
class NavViewModel(private val startRoute: Route) : ViewModel() {
    val backStack = mutableStateListOf(startRoute)

    /** Back to the start, e.g. when the navigation graph is shown again later. */
    fun reset() {
        backStack.clear()
        backStack.add(startRoute)
    }

    fun openChat(chat: ChatSummary) = openChat(Route.Chat(chat.chat, chat.name, chat.isDirect))

    /** Opening another chat replaces the open one instead of stacking chats. */
    fun openChat(route: Route.Chat) {
        // Coming from elsewhere (e.g. Settings): back to the chat list it was opened from.
        while (backStack.size > 1 && backStack.last().let { it !is Route.Chat && !it.isChatList }) {
            backStack.removeAt(backStack.lastIndex)
        }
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

    /** Leaves the add-account flow, back to where it was started. */
    fun finishAddAccount() {
        backStack.removeAll { it == Route.AddAccount || it == Route.MatrixLogin || it is Route.WhatsAppLink }
        if (backStack.isEmpty()) backStack.add(startRoute)
    }
}

/**
 * The back stack for one navigation graph. It survives configuration changes, but starts afresh
 * when the graph leaves the screen for real (e.g. main → onboarding after signing out of the last
 * account), so coming back never lands on a stale screen.
 */
@Composable
private fun rememberNav(key: String, startRoute: Route): NavViewModel {
    val nav: NavViewModel = viewModel(key = key) { NavViewModel(startRoute) }
    val activity = LocalActivity.current
    DisposableEffect(nav) {
        onDispose { if (activity?.isChangingConfigurations != true) nav.reset() }
    }
    return nav
}

/**
 * The app with at least one account. Inbox (list pane) + chat (detail pane): side by side on
 * large screens and unfolded foldables, one at a time on phones, with predictive back.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun MainNavigation(modifier: Modifier = Modifier) {
    val nav = rememberNav("nav:main", Route.Home)
    val app = LocalContext.current.applicationContext as EstuaryApplication

    // Chats opened from notifications and conversation shortcuts.
    LaunchedEffect(nav) {
        app.openChatRequests.filterNotNull().collect { target ->
            if (app.consumeOpenChat(target)) {
                nav.openChat(Route.Chat(target.chat, target.name, target.isDirect))
            }
        }
    }
    com.example.estuary.ui.settings.RequestBackgroundAccessOnce()
    IncomingVerificationPrompt(onOpen = { nav.push(Route.MatrixSecurity(it)) })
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
            entry<Route.Home>(
                metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NoChatSelected() }),
            ) {
                HomeScreen(
                    selectedChat = selectedChat,
                    onOpenChat = nav::openChat,
                    onOpenSpace = { space, name -> nav.push(Route.Space(space, name)) },
                    onOpenSettings = { nav.push(Route.Settings) },
                    onRelinkWhatsApp = { nav.push(Route.WhatsAppLink(it)) },
                    onNewChat = { nav.push(Route.NewChat) },
                    onCreateRoom = { nav.push(Route.CreateRoom(it)) },
                    onScanQr = { nav.push(Route.ScanQr) },
                    onRoomDirectory = { nav.push(Route.RoomDirectory) },
                )
            }
            entry<Route.Space>(
                metadata = ListDetailSceneStrategy.listPane(detailPlaceholder = { NoChatSelected() }),
            ) { route ->
                SpaceScreen(
                    space = route.space,
                    name = route.name,
                    selectedChat = selectedChat,
                    onOpenChat = nav::openChat,
                    onOpenSpace = { space, name -> nav.push(Route.Space(space, name)) },
                    onBack = nav::pop,
                )
            }
            entry<Route.NewChat> {
                NewChatScreen(onBack = nav::pop, onOpenChat = nav::openChat)
            }
            entry<Route.CreateRoom> { route ->
                CreateRoomScreen(
                    isSpace = route.isSpace,
                    onBack = nav::pop,
                    onCreated = { created ->
                        if (route.isSpace) {
                            nav.pop()
                            nav.push(Route.Space(created.chat, created.name))
                        } else {
                            nav.openChat(created)
                        }
                    },
                )
            }
            entry<Route.RoomDirectory> {
                RoomDirectoryScreen(
                    onBack = nav::pop,
                    onOpenChat = nav::openChat,
                    onOpenSpace = { space, name ->
                        nav.pop()
                        nav.push(Route.Space(space, name))
                    },
                )
            }
            entry<Route.ScanQr> {
                ScanQrScreen(onBack = nav::pop, onOpenChat = nav::openChat)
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
                SettingsScreen(
                    onBack = nav::pop,
                    onAddAccount = { nav.push(Route.AddAccount) },
                    onRelinkWhatsApp = { nav.push(Route.WhatsAppLink(it)) },
                    onOpenDiagnostics = { nav.push(Route.Diagnostics) },
                    onOpenAppearance = { nav.push(Route.Appearance) },
                    onOpenSecurity = { nav.push(Route.MatrixSecurity(it)) },
                )
            }
            entry<Route.Appearance> {
                AppearanceScreen(onBack = nav::pop)
            }
            entry<Route.MatrixSecurity> { route ->
                SecurityScreen(accountId = route.accountId, onBack = nav::pop)
            }
            entry<Route.Diagnostics> {
                CoreDiagnosticsScreen(onBack = nav::pop)
            }
            addAccountEntries(nav, canLeave = true)
        },
    )
}

/** The app without accounts: choose a network and sign in. */
@Composable
fun OnboardingNavigation(modifier: Modifier = Modifier) {
    val nav = rememberNav("nav:onboarding", Route.AddAccount)

    NavDisplay(
        backStack = nav.backStack,
        onBack = nav::pop,
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        modifier = modifier,
        // Once an account exists the app root switches to MainNavigation by itself.
        entryProvider = entryProvider { addAccountEntries(nav, canLeave = false) },
    )
}

/** The add-account flow. [canLeave]: whether there is somewhere to go back to from its start. */
private fun EntryProviderScope<Route>.addAccountEntries(nav: NavViewModel, canLeave: Boolean) {
    entry<Route.AddAccount> {
        AddAccountScreen(
            onBack = if (canLeave) nav::pop else null,
            onMatrix = { nav.push(Route.MatrixLogin) },
            onWhatsApp = { nav.push(Route.WhatsAppLink()) },
        )
    }
    entry<Route.MatrixLogin> {
        LoginScreen(onBack = nav::pop, onSignedIn = nav::finishAddAccount)
    }
    entry<Route.WhatsAppLink> { route ->
        WhatsAppLinkScreen(
            onBack = nav::pop,
            onLinked = nav::finishAddAccount,
            relinkAccountId = route.relinkAccountId,
        )
    }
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

/** Routes that show a list of chats (chats opened from them go next to them). */
private val Route.isChatList: Boolean
    get() = this == Route.Home || this is Route.Space
