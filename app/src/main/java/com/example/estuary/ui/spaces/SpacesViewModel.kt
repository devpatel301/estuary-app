package com.example.estuary.ui.spaces

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatSummary
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.InboxQuery
import com.example.estuary.core.SpaceChild
import com.example.estuary.core.SpaceChildren
import com.example.estuary.core.SpaceSummary
import com.example.estuary.core.SpaceView
import com.example.estuary.core.childrenFlow
import com.example.estuary.core.inboxFlow
import com.example.estuary.core.spacesFlow
import com.example.estuary.core.userMessage
import com.example.estuary.ui.inbox.PAGE_SIZE
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The Spaces tab: top-level spaces (Matrix) and communities (WhatsApp); `null` while loading. */
class SpacesViewModel(holder: CoreHolder) : ViewModel() {
    val spaces: StateFlow<List<SpaceSummary>?> = flow<List<SpaceSummary>?> {
        emitAll(holder.get().spacesFlow().map { all -> all.filter { it.isTopLevel } })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

data class SpaceUiState(
    val space: SpaceSummary? = null,
    /** Joined chats in this space loaded so far, most recent first; `null` while loading. */
    val chats: List<ChatSummary>? = null,
    /** More joined chats than loaded; scrolling down loads them. */
    val hasMore: Boolean = false,
    /** Sub-spaces, joined or not. */
    val subspaces: List<SpaceChild> = emptyList(),
    /** Rooms (groups) of the space the user isn't in. */
    val notJoined: List<SpaceChild> = emptyList(),
    /** The space's full list of children is still loading. */
    val childrenLoading: Boolean = true,
    val childrenComplete: Boolean = false,
    /** Children with a join request in flight. */
    val joining: Set<String> = emptySet(),
)

/** Where to go after joining a space's child. */
sealed interface JoinedChild {
    data class Chat(val chat: ChatSummary) : JoinedChild
    data class Space(val space: ChatRef, val name: String) : JoinedChild
}

/**
 * One space (or community): the user's chats in it, from the inbox index, and everything else it
 * contains from the server's hierarchy, joined or not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpaceViewModel(private val holder: CoreHolder, private val spaceRef: ChatRef) : ViewModel() {

    private val limit = MutableStateFlow(PAGE_SIZE)

    /** The space's own listing failed: fall back to the chats the inbox knows are in it. */
    private val childrenFailed = MutableStateFlow(false)
    private val joining = MutableStateFlow<Set<String>>(emptySet())

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private var view: SpaceView? = null
    private val opened = viewModelScope.async { holder.get().openSpace(spaceRef).also { view = it } }

    private val children: Flow<SpaceChildren?> = flow<SpaceChildren?> { emitAll(opened.await().childrenFlow()) }
        .onStart { emit(null) }
        .catch { e ->
            childrenFailed.value = true
            emit(SpaceChildren(children = emptyList(), loading = false, complete = true))
            _messages.trySend((e as? CoreException)?.userMessage() ?: e.toString())
        }

    private val _events = Channel<JoinedChild>(Channel.BUFFERED)
    val joined: Flow<JoinedChild> = _events.receiveAsFlow()


    val state: StateFlow<SpaceUiState> = flow {
        val core = holder.get()
        // "Your chats" are the joined *direct* children from the server's hierarchy (rooms of
        // sub-spaces stay in their sub-space); the inbox adds unread counts and previews.
        val joinedIds = children
            .map { c ->
                c?.children
                    ?.filter { !it.isSpace && it.membership == com.example.estuary.core.Membership.JOINED }
                    ?.map { it.chat.id }
            }
            .distinctUntilChanged()
        val chats = combine(limit, joinedIds, childrenFailed) { limit, ids, failed -> Triple(limit, ids, failed) }
            .flatMapLatest { (limit, ids, failed) ->
            if (failed) {
                core.inboxFlow(InboxQuery(space = spaceRef), limit)
            } else if (ids == null) {
                flowOf(null)
            } else {
                core.inboxFlow(InboxQuery(accountId = spaceRef.accountId, chatIds = ids), limit)
            }
        }
        emitAll(
            combine(core.spacesFlow(), chats, children, joining) { spaces, page, children, joining ->
                val all = children?.children.orEmpty()
                SpaceUiState(
                    space = spaces.firstOrNull { it.space == spaceRef },
                    chats = page?.chats,
                    hasMore = page != null && page.chats.size.toUInt() < page.total,
                    subspaces = all.filter { it.isSpace },
                    notJoined = all.filter { !it.isSpace && it.membership != com.example.estuary.core.Membership.JOINED },
                    childrenLoading = children?.loading ?: true,
                    childrenComplete = children?.complete ?: false,
                    joining = joining,
                )
            },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SpaceUiState())

    init {
        // Load the whole hierarchy (a few pages at most), so every joined room shows up.
        viewModelScope.launch {
            var pages = 0
            children.collect { c ->
                if (c != null && !c.loading && !c.complete && pages < MAX_AUTO_PAGES) {
                    pages++
                    try {
                        opened.await().loadMore()
                    } catch (_: CoreException) {
                    }
                }
            }
        }
    }

    /** Loads the next page of chats, once the current one has arrived. */
    fun loadMore() {
        val loaded = state.value.chats?.size ?: return
        if (state.value.hasMore && loaded >= limit.value) limit.update { it + PAGE_SIZE }
    }

    fun loadMoreChildren() {
        viewModelScope.launch {
            try {
                opened.await().loadMore()
            } catch (e: CoreException) {
                _messages.send(e.userMessage())
            }
        }
    }

    fun join(child: SpaceChild) {
        val id = child.chat.id
        if (id in joining.value) return
        joining.update { it + id }
        viewModelScope.launch {
            try {
                val chat = opened.await().join(id)
                _events.send(
                    if (child.isSpace) JoinedChild.Space(child.chat, child.name) else JoinedChild.Chat(chat),
                )
            } catch (e: CoreException) {
                _messages.send(e.userMessage())
            } finally {
                joining.update { it - id }
            }
        }
    }

    override fun onCleared() {
        view?.close()
    }
}

/** Hierarchy pages loaded automatically when a space opens. */
private const val MAX_AUTO_PAGES = 10
