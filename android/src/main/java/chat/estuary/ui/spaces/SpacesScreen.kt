package chat.estuary.ui.spaces

import chat.estuary.ui.common.chatNameStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import chat.estuary.EstuaryApplication
import chat.estuary.prefs.SpaceSort
import chat.estuary.ui.common.NetworkBadge
import chat.estuary.ui.common.networkName
import chat.estuary.ui.common.formatChatTimestamp
import chat.estuary.ui.inbox.CountBadge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import chat.estuary.R
import chat.estuary.core.Account
import chat.estuary.core.ChatRef
import chat.estuary.core.ChatSummary
import chat.estuary.core.Membership
import chat.estuary.core.NetworkKind
import chat.estuary.core.SpaceChild
import chat.estuary.core.SpaceSummary
import chat.estuary.ui.common.InitialsAvatar
import chat.estuary.ui.home.AccountFilterChip
import chat.estuary.ui.common.LoadMoreEffect
import chat.estuary.ui.common.coreViewModel
import chat.estuary.ui.inbox.ChatRow
import chat.estuary.ui.inbox.EmptyState
import chat.estuary.ui.inbox.SectionHeader
import chat.estuary.ui.inbox.SpaceGroupingMenuItem

/** Spaces and communities get rounded squares instead of circles, to tell them apart from chats. */
private val SpaceShape = RoundedCornerShape(percent = 28)

/** The Spaces tab: Matrix spaces and WhatsApp communities of all accounts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpacesTab(
    onOpenSpace: (ChatRef, String) -> Unit,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
    /** Only this account's spaces (picked with a long press on the Spaces tab). */
    accountId: String? = null,
    account: Account? = null,
    onClearAccount: () -> Unit = {},
) {
    val viewModel = coreViewModel { SpacesViewModel(it) }
    val spaces by viewModel.spaces.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext as EstuaryApplication
    val prefs by app.prefs.prefs.collectAsStateWithLifecycle()
    var filters by remember { mutableStateOf(emptySet<SpaceFilter>()) }
    val all = spaces?.let { all -> if (accountId == null) all else all.filter { it.space.accountId == accountId } }
    // Network filters only when there are spaces of both networks to tell apart.
    val bothNetworks = all.orEmpty().map { it.space.network }.toSet().size > 1
    // Scrolling down slides the title away and leaves the chips, as on the Chats tab.
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tab_spaces), style = MaterialTheme.typography.headlineSmall) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        // The chips sit on the page above the list, as on the Chats tab (the list doesn't scroll
        // under them).
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            SpaceFilterRow(
                sort = prefs.spacesSort,
                onSort = { sort -> app.prefs.update { it.copy(spacesSort = sort) } },
                filters = filters,
                networks = bothNetworks && account == null,
                onToggle = { filter ->
                    filters = if (filter in filters) {
                        filters - filter
                    } else {
                        // Matrix and WhatsApp exclude each other.
                        filters - filter.excluded() + filter
                    }
                },
                account = account,
                onClearAccount = onClearAccount,
            )
            val list = all?.let { remember(it, filters, prefs.spacesSort) { arrange(it, filters, prefs.spacesSort) } }
            when {
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                list.isEmpty() && filters.isNotEmpty() -> EmptyState(
                    title = stringResource(R.string.spaces_filtered_empty),
                    body = stringResource(R.string.spaces_filtered_empty_hint),
                )
                list.isEmpty() -> EmptyState(
                    title = stringResource(R.string.spaces_empty),
                    body = stringResource(R.string.spaces_empty_hint),
                )
                else -> LazyColumn(
                    contentPadding = PaddingValues(
                        top = 4.dp,
                        bottom = padding.calculateBottomPadding() + bottomClearance,
                    ),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(list, key = { "${it.space.accountId}:${it.space.id}" }) { space ->
                        SpaceRow(space, onClick = { onOpenSpace(space.space, space.name) })
                    }
                }
            }
        }
    }
}

/** Quick filters of the Spaces tab, like the Chats tab's. */
enum class SpaceFilter {
    /** Spaces with unread chats. */
    Unread,
    Matrix,
    WhatsApp,
    ;

    /** The filter this one can't be combined with. */
    fun excluded(): Set<SpaceFilter> = when (this) {
        Matrix -> setOf(WhatsApp)
        WhatsApp -> setOf(Matrix)
        Unread -> emptySet()
    }
}

/** [spaces] (by name, as the core lists them) with [filters] applied, in [sort] order. */
private fun arrange(spaces: List<SpaceSummary>, filters: Set<SpaceFilter>, sort: SpaceSort): List<SpaceSummary> {
    val shown = spaces.filter { space ->
        (SpaceFilter.Unread !in filters || space.unreadChatCount > 0u || space.mentionChatCount > 0u) &&
            (SpaceFilter.Matrix !in filters || space.space.network == NetworkKind.MATRIX) &&
            (SpaceFilter.WhatsApp !in filters || space.space.network == NetworkKind.WHATS_APP)
    }
    return when (sort) {
        SpaceSort.Alphabetical -> shown
        // Spaces without any activity (nothing joined yet) last, by name.
        SpaceSort.Recent -> shown.sortedByDescending { it.lastActivityMs ?: 0uL }
    }
}

/** The order (a chip with a menu) and the quick filters of the Spaces tab. */
@Composable
private fun SpaceFilterRow(
    sort: SpaceSort,
    onSort: (SpaceSort) -> Unit,
    filters: Set<SpaceFilter>,
    networks: Boolean,
    onToggle: (SpaceFilter) -> Unit,
    account: Account?,
    onClearAccount: () -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (account != null) {
            item(key = "account") { AccountFilterChip(account, onClearAccount) }
        }
        item(key = "sort") {
            var open by remember { mutableStateOf(false) }
            Box {
                FilterChip(
                    selected = false,
                    onClick = { open = true },
                    label = {
                        Text(
                            stringResource(
                                if (sort == SpaceSort.Recent) R.string.spaces_sort_recent_short else R.string.spaces_sort_name_short,
                            ),
                        )
                    },
                    trailingIcon = { Icon(Icons.Default.ArrowDropDown, stringResource(R.string.spaces_sort), Modifier.size(18.dp)) },
                )
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    listOf(
                        SpaceSort.Recent to R.string.spaces_sort_recent,
                        SpaceSort.Alphabetical to R.string.spaces_sort_name,
                    ).forEach { (option, label) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            trailingIcon = { if (option == sort) Icon(Icons.Default.Check, null) },
                            onClick = {
                                open = false
                                onSort(option)
                            },
                        )
                    }
                }
            }
        }
        val available = SpaceFilter.entries.filter { networks || it == SpaceFilter.Unread }
        items(available, key = { it.name }) { filter ->
            FilterChip(
                selected = filter in filters,
                onClick = { onToggle(filter) },
                leadingIcon = when (filter) {
                    SpaceFilter.Matrix -> { { NetworkBadge(NetworkKind.MATRIX, Modifier.size(18.dp)) } }
                    SpaceFilter.WhatsApp -> { { NetworkBadge(NetworkKind.WHATS_APP, Modifier.size(18.dp)) } }
                    SpaceFilter.Unread -> null
                },
                label = {
                    Text(
                        when (filter) {
                            SpaceFilter.Unread -> stringResource(R.string.filter_unread)
                            SpaceFilter.Matrix -> networkName(NetworkKind.MATRIX)
                            SpaceFilter.WhatsApp -> networkName(NetworkKind.WHATS_APP)
                        },
                    )
                },
            )
        }
    }
}

/**
 * One space or community: its sub-spaces, the user's chats in it, and the rooms (groups) they
 * haven't joined, which can be joined from here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpaceScreen(
    space: ChatRef,
    name: String,
    selectedChat: ChatRef?,
    onOpenChat: (ChatSummary) -> Unit,
    onOpenSpace: (ChatRef, String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The space's info and settings (members, rooms, permissions, …). */
    onOpenInfo: () -> Unit = {},
    /** A chat's info, from tapping its avatar. */
    onOpenChatInfo: ((ChatRef) -> Unit)? = null,
) {
    val viewModel = coreViewModel(key = "space:${space.accountId}:${space.id}") { SpaceViewModel(it, space) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.joined.collect { joined ->
            when (joined) {
                is JoinedChild.Chat -> onOpenChat(joined.chat)
                is JoinedChild.Space -> onOpenSpace(joined.space, joined.name)
            }
        }
    }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onOpenInfo)) {
                        InitialsAvatar(
                            state.space?.name ?: name,
                            space.id,
                            size = 36.dp,
                            network = space.network,
                            shape = SpaceShape,
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(state.space?.name ?: name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = onOpenInfo) {
                        Icon(Icons.Default.Info, stringResource(R.string.space_info))
                    }
                    // Grouping its chats in the Chats list.
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, stringResource(R.string.space_more_options))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            SpaceGroupingMenuItem(space)
                        }
                    }
                },
            )
        },
    ) { padding ->
        val chats = state.chats
        val nothing = chats?.isEmpty() == true && state.subspaces.isEmpty() && state.notJoined.isEmpty()
        when {
            chats == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            nothing && !state.childrenLoading -> EmptyState(
                title = stringResource(R.string.space_empty),
                body = stringResource(R.string.space_empty_hint),
                modifier = Modifier.padding(padding),
            )
            else -> {
                val listState = rememberLazyListState()
                LoadMoreEffect(listState, enabled = state.hasMore, itemCount = chats.size, onLoadMore = viewModel::loadMore)
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding() + 4.dp,
                        bottom = padding.calculateBottomPadding() + 16.dp,
                    ),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (state.subspaces.isNotEmpty()) {
                        item(key = "header:spaces") { SectionHeader(stringResource(R.string.tab_spaces)) }
                        items(state.subspaces, key = { "space:${it.chat.id}" }) { child ->
                            SpaceChildRow(
                                child = child,
                                joining = child.chat.id in state.joining,
                                onOpen = { onOpenSpace(child.chat, child.name) },
                                onJoin = { viewModel.join(child) },
                            )
                        }
                    }
                    if (chats.isNotEmpty()) {
                        item(key = "header:chats") { SectionHeader(stringResource(R.string.space_your_chats)) }
                        items(chats, key = { "chat:${it.chat.id}" }) { chat ->
                            ChatRow(
                                chat,
                                selected = chat.chat == selectedChat,
                                onClick = { onOpenChat(chat) },
                                onAvatarClick = onOpenChatInfo?.let { open -> { open(chat.chat) } },
                            )
                        }
                    }
                    if (state.notJoined.isNotEmpty()) {
                        item(key = "header:not-joined") {
                            SectionHeader(
                                stringResource(
                                    if (space.network == NetworkKind.WHATS_APP) R.string.space_more_groups else R.string.space_more_rooms,
                                ),
                            )
                        }
                        items(state.notJoined, key = { "room:${it.chat.id}" }) { child ->
                            SpaceChildRow(
                                child = child,
                                joining = child.chat.id in state.joining,
                                onOpen = { viewModel.join(child) },
                                onJoin = { viewModel.join(child) },
                            )
                        }
                    }
                    item { // Unkeyed: a keyed footer would hold the scroll position as items load above it.
                        when {
                            state.childrenLoading -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                            !state.childrenComplete -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = viewModel::loadMoreChildren) {
                                    Text(stringResource(R.string.space_load_more))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A sub-space, or a room the user hasn't joined, with what can be done with it. */
@Composable
private fun SpaceChildRow(child: SpaceChild, joining: Boolean, onOpen: () -> Unit, onJoin: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = if (child.isSpace) onOpen else onJoin)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        InitialsAvatar(
            child.name,
            child.chat.id,
            size = 44.dp,
            avatarUrl = child.avatarUrl,
            accountId = child.chat.accountId,
            shape = if (child.isSpace) SpaceShape else null,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(child.name, style = chatNameStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val summary = listOfNotNull(
                child.topic,
                if (child.isSpace) {
                    pluralStringResource(R.plurals.space_rooms, child.childrenCount.toInt(), child.childrenCount.toInt())
                } else {
                    pluralStringResource(R.plurals.space_members, child.memberCount.toInt(), child.memberCount.toInt())
                },
            ).joinToString(" · ")
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            joining -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            child.membership == Membership.JOINED -> Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            child.isSpace -> Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onJoin) { Text(stringResource(R.string.space_join)) }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> FilledTonalButton(onClick = onJoin) {
                Text(
                    stringResource(
                        if (child.membership == Membership.INVITED) R.string.invite_accept else R.string.space_join,
                    ),
                )
            }
        }
    }
}

@Composable
private fun SpaceRow(space: SpaceSummary, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        InitialsAvatar(
            space.name,
            space.space.id,
            size = 52.dp,
            network = space.space.network,
            shape = SpaceShape,
            avatarUrl = space.avatarUrl,
            accountId = space.space.accountId,
        )
        Spacer(Modifier.width(12.dp))
        val colors = MaterialTheme.colorScheme
        val unread = space.unreadChatCount > 0u || space.mentionChatCount > 0u
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    space.name,
                    style = chatNameStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                space.lastActivityMs?.let { ms ->
                    val time = remember(ms) { formatChatTimestamp(ms) }
                    Text(
                        time,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                        color = if (unread) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(
                        R.plurals.space_summary,
                        space.joinedChatCount.toInt(),
                        space.joinedChatCount.toInt(),
                        space.memberCount.toInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                when {
                    space.mentionChatCount > 0u -> CountBadge("@", colors.primary, colors.onPrimary, null)
                    space.unreadChatCount > 0u -> CountBadge(
                        space.unreadChatCount.toString(),
                        colors.primary,
                        colors.onPrimary,
                        pluralStringResource(R.plurals.spaces_unread_chats, space.unreadChatCount.toInt(), space.unreadChatCount.toInt()),
                    )
                }
            }
        }
    }
}
