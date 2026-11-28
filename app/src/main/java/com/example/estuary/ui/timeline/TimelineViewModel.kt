package com.example.estuary.ui.timeline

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
)

class TimelineViewModel(
    holder: CoreHolder,
    chat: ChatRef,
    private val isDirect: Boolean,
) : ViewModel() {

    private var timeline: ChatTimeline? = null
    private val opened = viewModelScope.async {
        holder.get().openTimeline(chat).also { timeline = it }
    }

    private val _state = MutableStateFlow(TimelineUiState())
    val state: StateFlow<TimelineUiState> = _state.asStateFlow()

    private var markReadJob: Job? = null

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

    /** Sends [text], as a reply if one is being composed. */
    fun send(text: String) {
        if (text.isBlank()) return
        val replyTo = _state.value.replyTo?.eventId
        _state.update { it.copy(replyTo = null) }
        viewModelScope.launch {
            try {
                val timeline = opened.await()
                if (replyTo != null) timeline.sendReply(text, replyTo) else timeline.sendText(text)
            } catch (e: CoreException) {
                _state.update { it.copy(error = e.userMessage()) }
            }
        }
    }

    fun startReply(event: TimelineEvent) {
        if (event.canReply && event.eventId != null) _state.update { it.copy(replyTo = event) }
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
