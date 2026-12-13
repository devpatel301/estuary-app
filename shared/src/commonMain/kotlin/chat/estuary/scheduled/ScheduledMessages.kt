package chat.estuary.scheduled

import chat.estuary.core.ChatRef
import chat.estuary.core.CoreHolder
import chat.estuary.core.FormattedText
import chat.estuary.core.Mention
import chat.estuary.core.NetworkKind
import chat.estuary.prefs.KeyValueStore
import chat.estuary.prefs.boolean
import chat.estuary.prefs.int
import chat.estuary.prefs.long
import chat.estuary.prefs.string
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * A message the user wrote to go out later ("hold Send"), in both networks. Kept on the device
 * and sent by the app at [atMs] (Matrix's server-side delayed events are off on most servers,
 * and WhatsApp has none), so the device has to be on and the app running then.
 */
data class ScheduledMessage(
    val id: String = newId(),
    val chat: ChatRef,
    /** When it's to go out (Unix ms). */
    val atMs: Long,
    val text: FormattedText,
    val mentions: List<Mention>,
    /** The message it replies to (event id). */
    val replyTo: String? = null,
    /** Failed tries so far; after [MAX_ATTEMPTS] it waits for the user. */
    val attempts: Int = 0,
    /** The next try after a failure (Unix ms). */
    val retryAtMs: Long? = null,
) {
    /** It gave up: shown as not sent, until the user tries again or deletes it. */
    val failed: Boolean get() = attempts >= MAX_ATTEMPTS

    /** When the app next tries to send it; `null` once it gave up. */
    val dueAtMs: Long? get() = if (failed) null else retryAtMs ?: atMs

    companion object {
        const val MAX_ATTEMPTS = 8
    }
}

@OptIn(ExperimentalUuidApi::class)
private fun newId(): String = Uuid.random().toString()

@OptIn(ExperimentalTime::class)
private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

/** Wakes the app when a scheduled message is due: Android's alarms, a timer elsewhere. */
interface Wakeups {
    /** Wakes the app at [atMs] (replacing the wake-up set before); `null` clears it. */
    fun set(atMs: Long?)

    /** Whether wake-ups come on the minute (Android may hold them unless allowed exact alarms). */
    val exact: Boolean

    /** Asks the user to allow exact wake-ups (Android's settings page for it). */
    fun requestExact() {}
}

/** [Wakeups] while the app runs (the desktop): a timer in [scope] that calls [wake]. */
class TimerWakeups(private val scope: CoroutineScope, private val wake: suspend () -> Unit) : Wakeups {
    private var timer: Job? = null

    override fun set(atMs: Long?) {
        timer?.cancel()
        timer = atMs?.let { at ->
            scope.launch {
                delay((at - nowMs()).coerceAtLeast(0))
                wake()
            }
        }
    }

    override val exact: Boolean get() = true
}

/**
 * The scheduled messages, kept in [stored] (one JSON array, as the Android app has always kept
 * them), and their sending: [wakeups] wakes the app for the next one due, which then calls
 * [sendDue]. From [chat.estuary.app.AppServices.scheduled].
 */
class ScheduledMessages(
    private val stored: KeyValueStore,
    private val core: CoreHolder,
    private val wakeups: Wakeups,
) {
    private val all = MutableStateFlow(load())
    private val sending = Mutex()

    val flow: StateFlow<List<ScheduledMessage>> = all.asStateFlow()

    /** Whether they go out on the minute (else the system may delay them a while). */
    val exact: Boolean get() = wakeups.exact

    /** Asks the user to allow exact wake-ups, so messages go on the minute. */
    fun requestExact() = wakeups.requestExact()

    /** Keeps [message] (replacing one with its id) and sets the wake-up for the next one. */
    fun put(message: ScheduledMessage) = change { list -> list.filterNot { it.id == message.id } + message }

    fun remove(id: String) = change { list -> list.filterNot { it.id == id } }

    /** Sets the wake-up for the next message due again (after a restart, or a reboot). */
    fun rearm() = wakeups.set(all.value.mapNotNull { it.dueAtMs }.minOrNull())

    /** Sends every message that's due. */
    suspend fun sendDue() = sending.withLock {
        val now = nowMs()
        for (message in all.value.filter { (it.dueAtMs ?: Long.MAX_VALUE) <= now }) {
            send(message)
        }
    }

    /** Sends [message] now; it's kept for a later try if that fails. */
    suspend fun send(message: ScheduledMessage) {
        try {
            val timeline = core.get().openTimeline(message.chat)
            try {
                timeline.sendFormatted(message.text, message.replyTo, message.mentions)
            } finally {
                timeline.destroy()
            }
            remove(message.id)
        } catch (e: Exception) {
            val attempts = message.attempts + 1
            // A minute, then longer, up to a quarter of an hour.
            val wait = (60_000L shl (attempts - 1).coerceAtMost(4)).coerceAtMost(15 * 60_000L)
            put(message.copy(attempts = attempts, retryAtMs = nowMs() + wait))
        }
    }

    /** Tries a message that gave up again, now. */
    fun retry(message: ScheduledMessage) = put(message.copy(attempts = 0, retryAtMs = nowMs()))

    private fun change(how: (List<ScheduledMessage>) -> List<ScheduledMessage>) {
        val now = all.updateAndGet { how(it).sortedBy(ScheduledMessage::atMs) }
        stored.edit { putString(KEY, JsonArray(now.map(::encode)).toString()) }
        rearm()
    }

    private fun load(): List<ScheduledMessage> {
        val json = stored.getString(KEY) ?: return emptyList()
        return runCatching {
            Json.parseToJsonElement(json).jsonArray.mapNotNull { runCatching { decode(it.jsonObject) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private fun encode(m: ScheduledMessage): JsonObject = buildJsonObject {
        put("id", m.id)
        put("account", m.chat.accountId)
        put("network", m.chat.network.name)
        put("chat", m.chat.id)
        put("at", m.atMs)
        put("body", m.text.body)
        m.text.html?.let { put("html", it) }
        put("markdown", m.text.markdown)
        put("emote", m.text.emote)
        put("mentions", buildJsonArray {
            m.mentions.forEach { add(buildJsonObject { put("user", it.userId); put("text", it.text) }) }
        })
        m.replyTo?.let { put("replyTo", it) }
        put("attempts", m.attempts)
        m.retryAtMs?.let { put("retryAt", it) }
    }

    private fun decode(o: JsonObject): ScheduledMessage = ScheduledMessage(
        id = o.string("id")!!,
        chat = ChatRef(o.string("account")!!, NetworkKind.valueOf(o.string("network")!!), o.string("chat")!!),
        atMs = o.long("at")!!,
        text = FormattedText(
            body = o.string("body")!!,
            html = o.string("html"),
            markdown = o.boolean("markdown") ?: false,
            emote = o.boolean("emote") ?: false,
        ),
        mentions = (o["mentions"] as? JsonArray).orEmpty().map {
            val mention = it.jsonObject
            Mention(mention.string("user")!!, mention.string("text")!!)
        },
        replyTo = o.string("replyTo"),
        attempts = o.int("attempts") ?: 0,
        retryAtMs = o.long("retryAt"),
    )

    private companion object {
        const val KEY = "messages"
    }
}
