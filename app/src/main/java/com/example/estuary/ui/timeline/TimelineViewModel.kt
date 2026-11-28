package com.example.estuary.ui.timeline

import com.example.estuary.core.inboxFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.SharingStarted
import com.example.estuary.core.typingFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.estuary.core.ChatRef
import com.example.estuary.core.ChatTimeline
import com.example.estuary.core.CoreException
import com.example.estuary.core.CoreHolder
import com.example.estuary.core.EventContent
import com.example.estuary.core.StateChange
import com.example.estuary.core.TimelineEvent
import com.example.estuary.core.TimelineItem
import com.example.estuary.core.TimelineItemContent
import com.example.estuary.core.itemsFlow
import com.example.estuary.core.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A display row; [key] is stable across updates of the same item. */
sealed interface TimelineRow {
    val key: String

    data class Bubble(
        override val key: String,
        val event: TimelineEvent,
        /** First of consecutive messages from the same sender (shows name, rounder top). */
        val groupStart: Boolean,
        /** Last of the group (rounder bottom, extra spacing after). */
        val groupEnd: Boolean,
        val showSender: Boolean,
        /** Others' messages in groups leave room for the sender's picture (shown on the last). */
        val avatarSlot: Boolean = false,
    ) : TimelineRow

    data class Notice(override val key: String, val change: StateChange) : TimelineRow
    data class DateDivider(override val key: String, val timestampMs: ULong) : TimelineRow
    data class ReadMarker(override val key: String) : TimelineRow
    data class Start(override val key: String) : TimelineRow
}

data class TimelineUiState(
    /** Oldest first; `null` while the timeline opens. */
    val rows: List<TimelineRow>? = null,
    val paginating: Boolean = false,
    val reachedStart: Boolean = false,
    val error: String? = null,
    /** The newest event, e.g. for the notification behind a bubble. */
    val latest: TimelineEvent? = null,
    /** The message the composer replies to. */
    val replyTo: TimelineEvent? = null,
    /** The user's message being edited in the composer. */
    val editing: TimelineEvent? = null,
)

class TimelineViewModel(
    holder: CoreHolder,
    private val chat: ChatRef,
    private val isDirect: Boolean,
) : ViewModel() {

    private var timeline: ChatTimeline? = null
    private val opened = viewModelScope.async {
        holder.get().openTimeline(chat).also { timeline = it }
    }

    private val _state = MutableStateFlow(TimelineUiState())
    val state: StateFlow<TimelineUiState> = _state.asStateFlow()

    private var markReadJob: Job? = null

    /** The chat as the inbox shows it (for its avatar). */
    val summary: StateFlow<com.example.estuary.core.ChatSummary?> = flow {
        emitAll(
            holder.get()
                .inboxFlow(com.example.estuary.core.InboxQuery(accountId = chat.accountId, chatIds = listOf(chat.id)), 1)
                .map { it.chats.firstOrNull() },
        )
    }
        .catch { emit(null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Names of the others typing; followed only while the chat is on screen. */
    val typing: StateFlow<List<String>> = flow { emitAll(opened.await().typingFlow()) }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyList())

    /** When we last told the others we're typing (0: we aren't). */
    private var typingSentAt = 0L
    private var stopTypingJob: Job? = null

    init {
        viewModelScope.launch {
            try {
                opened.await().itemsFlow()
                    .map { items -> toRows(items, isDirect) to items.lastOrNull { it.message() != null }.message() }
                    .flowOn(Dispatchers.Default)
                    .collect { (rows, latest) ->
                        _state.update { state ->
                            state.copy(
                                rows = rows,
                                reachedStart = state.reachedStart || rows.firstOrNull() is TimelineRow.Start,
                                latest = latest,
                            )
                        }
                    }
            } catch (e: CoreException) {
                _state.update { it.copy(rows = emptyList(), error = e.userMessage()) }
            }
        }
    }

    fun loadOlder() {
        val current = _state.value
        if (current.paginating || current.reachedStart || current.rows == null) return
        _state.update { it.copy(paginating = true) }
        viewModelScope.launch {
            try {
                val reachedStart = opened.await().paginateBackwards()
                _state.update { it.copy(reachedStart = it.reachedStart || reachedStart) }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(paginating = false) }
            }
        }
    }

    /** Sends [text]: the new text of the message being edited, a reply, or a new message. */
    fun send(text: String) {
        if (text.isBlank()) return
        val replyTo = _state.value.replyTo?.eventId
        val editing = _state.value.editing?.eventId
        _state.update { it.copy(replyTo = null, editing = null) }
        stopTyping()
        viewModelScope.launch {
            try {
                val timeline = opened.await()
                when {
                    editing != null -> timeline.edit(editing, text)
                    replyTo != null -> timeline.sendReply(text, replyTo)
                    else -> timeline.sendText(text)
                }
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    fun startReply(event: TimelineEvent) {
        if (event.canReply && event.eventId != null) _state.update { it.copy(replyTo = event, editing = null) }
    }

    fun startEdit(event: TimelineEvent) {
        if (event.canEdit && event.eventId != null) _state.update { it.copy(editing = event, replyTo = null) }
    }

    fun cancelEdit() = _state.update { it.copy(editing = null) }

    fun toggleReaction(event: TimelineEvent, key: String) = action(event) { id -> toggleReaction(id, key) }

    fun delete(event: TimelineEvent) = action(event) { id -> delete(id) }

    fun vote(event: TimelineEvent, answers: List<String>) = action(event) { id -> vote(id, answers) }

    fun endPoll(event: TimelineEvent) = action(event) { id -> endPoll(id) }

    fun sendPoll(question: String, answers: List<String>, multiple: Boolean, disclosed: Boolean) {
        viewModelScope.launch {
            try {
                opened.await().sendPoll(question, answers, if (multiple) answers.size.toUInt() else 1u, disclosed)
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    private fun action(event: TimelineEvent, block: suspend ChatTimeline.(String) -> Unit) {
        val id = event.eventId ?: return
        viewModelScope.launch {
            try {
                opened.await().block(id)
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    /** The composer's text changed: tell the others we're typing (at most every few seconds). */
    fun onComposerChanged(text: String) {
        if (text.isBlank()) {
            stopTyping()
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - typingSentAt > TYPING_REPEAT_MS) {
            typingSentAt = now
            viewModelScope.launch { sendTyping(true) }
        }
        stopTypingJob?.cancel()
        stopTypingJob = viewModelScope.launch {
            delay(TYPING_IDLE_MS)
            stopTyping()
        }
    }

    private fun stopTyping() {
        stopTypingJob?.cancel()
        if (typingSentAt == 0L) return
        typingSentAt = 0L
        viewModelScope.launch { sendTyping(false) }
    }

    private suspend fun sendTyping(typing: Boolean) {
        try {
            opened.await().setTyping(typing)
        } catch (_: CoreException) {
            // Best effort.
        }
    }

    fun cancelReply() = _state.update { it.copy(replyTo = null) }

    /** Called while the chat is visible and new items arrive; debounced. */
    fun markAsRead() {
        markReadJob?.cancel()
        markReadJob = viewModelScope.launch {
            delay(MARK_READ_DEBOUNCE_MS)
            try {
                opened.await().markAsRead()
            } catch (_: CoreException) {
                // Best effort; retried on the next update.
            }
        }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    override fun onCleared() {
        timeline?.close()
    }

    private companion object {
        const val MARK_READ_DEBOUNCE_MS = 750L
        const val TYPING_REPEAT_MS = 4_000L
        const val TYPING_IDLE_MS = 5_000L
    }
}

private const val GROUP_WINDOW_MS = 5 * 60 * 1000L

private fun TimelineItem?.message(): TimelineEvent? {
    val event = (this?.content as? TimelineItemContent.Event)?.event ?: return null
    return event.takeIf { it.content is EventContent.Message }
}

private fun sameGroup(earlier: TimelineEvent?, later: TimelineEvent?): Boolean =
    earlier != null && later != null && earlier.senderId == later.senderId &&
        later.timestampMs.toLong() - earlier.timestampMs.toLong() in 0..GROUP_WINDOW_MS

internal fun toRows(items: List<TimelineItem>, isDirect: Boolean): List<TimelineRow> {
    val rows = ArrayList<TimelineRow>(items.size)
    items.forEachIndexed { i, item ->
        when (val content = item.content) {
            is TimelineItemContent.Event -> when (val eventContent = content.event.content) {
                is EventContent.State -> rows += TimelineRow.Notice(item.id, eventContent.change)
                is EventContent.Message -> {
                    val event = content.event
                    val groupStart = !sameGroup(items.getOrNull(i - 1).message(), event)
                    rows += TimelineRow.Bubble(
                        key = item.id,
                        event = event,
                        groupStart = groupStart,
                        groupEnd = !sameGroup(event, items.getOrNull(i + 1).message()),
                        showSender = groupStart && !event.isOwn && !isDirect,
                        avatarSlot = !event.isOwn && !isDirect,
                    )
                }
            }
            is TimelineItemContent.DateDivider -> rows += TimelineRow.DateDivider(item.id, content.timestampMs)
            is TimelineItemContent.ReadMarker -> rows += TimelineRow.ReadMarker(item.id)
            is TimelineItemContent.TimelineStart -> rows += TimelineRow.Start(item.id)
        }
    }
    return rows
}
