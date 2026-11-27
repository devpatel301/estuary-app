package com.example.estuary.core

// Kotlin-side adapters over the UniFFI-generated bindings (estuary_core.kt, generated at build
// time into the same package). The core pushes state through listener callbacks and returns a
// TaskHandle; these helpers turn that into cold Flows with structured cancellation: collecting
// starts the Rust task, cancelling the collector stops it.

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlin.time.Duration

/** All accounts (in the order they were added) and their connection state. */
fun EstuaryCore.accountsFlow(): Flow<List<Account>> = callbackFlow {
    val handle = subscribeAccounts(object : AccountsListener {
        override fun onAccounts(accounts: List<Account>) {
            trySend(accounts)
        }
    })
    awaitClose { handle.cancel(); handle.close() }
}.conflate()

/** The unified chat list, most recently active first. */
fun EstuaryCore.chatsFlow(): Flow<List<ChatSummary>> = callbackFlow {
    val handle = subscribeChats(object : ChatListListener {
        override fun onChats(chats: List<ChatSummary>) {
            trySend(chats)
        }
    })
    awaitClose { handle.cancel(); handle.close() }
}.conflate()

/** The timeline's items (oldest first), re-emitted after every batch of diffs. */
fun ChatTimeline.itemsFlow(): Flow<List<TimelineItem>> = callbackFlow {
    val items = ArrayList<TimelineItem>()
    val handle = subscribe(object : TimelineListener {
        override fun onDiffs(diffs: List<TimelineDiff>) {
            // Batches arrive one at a time on a core thread; the lock is for visibility only.
            synchronized(items) {
                diffs.forEach(items::applyDiff)
                trySend(items.toList())
            }
        }
    })
    awaitClose { handle.cancel(); handle.close() }
}.conflate()

/** Applies one core diff to a mirror of the timeline. */
internal fun MutableList<TimelineItem>.applyDiff(diff: TimelineDiff) {
    when (diff) {
        is TimelineDiff.Reset -> {
            clear()
            addAll(diff.items)
        }
        is TimelineDiff.Append -> addAll(diff.items)
        is TimelineDiff.PushFront -> add(0, diff.item)
        is TimelineDiff.PushBack -> add(diff.item)
        is TimelineDiff.PopFront -> if (isNotEmpty()) removeAt(0)
        is TimelineDiff.PopBack -> if (isNotEmpty()) removeAt(lastIndex)
        is TimelineDiff.Insert -> add(diff.index.toInt(), diff.item)
        is TimelineDiff.Set -> set(diff.index.toInt(), diff.item)
        is TimelineDiff.Remove -> removeAt(diff.index.toInt())
        is TimelineDiff.Truncate -> subList(diff.length.toInt().coerceAtMost(size), size).clear()
        is TimelineDiff.Clear -> clear()
    }
}

/**
 * Heartbeats from the core (diagnostics). Conflated: a slow collector only sees the latest.
 */
fun EstuaryCore.heartbeats(interval: Duration): Flow<Heartbeat> = callbackFlow {
    val handle = subscribeHeartbeat(
        intervalMs = interval.inWholeMilliseconds.coerceIn(1, UInt.MAX_VALUE.toLong()).toUInt(),
        listener = object : HeartbeatListener {
            override fun onHeartbeat(heartbeat: Heartbeat) {
                trySend(heartbeat)
            }
        },
    )
    awaitClose { handle.cancel(); handle.close() }
}.conflate()

/** A short, user-presentable description of a core error. */
fun Throwable.userMessage(): String {
    val reason = when (this) {
        is CoreException.InvalidArgument -> reason
        is CoreException.Storage -> reason
        is CoreException.Task -> reason
        is CoreException.Network -> reason
        is CoreException.Authentication -> reason
        is CoreException.Unsupported -> reason
        is CoreException.NotFound -> reason
        is CoreException.NotSignedIn -> reason
        else -> message ?: toString()
    }
    return reason.replaceFirstChar { it.uppercase() }
}
