package chat.estuary.scheduled

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import chat.estuary.EstuaryApplication
import chat.estuary.core.ChatRef
import chat.estuary.core.FormattedText
import chat.estuary.core.Mention
import chat.estuary.core.NetworkKind
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * A message the user wrote to go out later ("hold Send"), in both networks. Kept on the device
 * and sent by the app at [atMs] (Matrix's server-side delayed events are off on most servers,
 * and WhatsApp has none), so the phone has to be on and the app running then: it normally is,
 * keeping the connections open.
 */
data class ScheduledMessage(
    val id: String = UUID.randomUUID().toString(),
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

/** The scheduled messages, kept in the app's preferences. */
object ScheduledMessages {
    private const val PREFS = "scheduled_messages"
    private const val KEY = "messages"
    private val all = MutableStateFlow<List<ScheduledMessage>>(emptyList())
    private var loaded = false

    fun flow(context: Context): StateFlow<List<ScheduledMessage>> {
        load(context)
        return all.asStateFlow()
    }

    fun all(context: Context): List<ScheduledMessage> {
        load(context)
        return all.value
    }

    /** Keeps [message] (replacing one with its id) and sets the alarm for the next one. */
    fun put(context: Context, message: ScheduledMessage) {
        change(context) { list -> list.filterNot { it.id == message.id } + message }
    }

    fun remove(context: Context, id: String) {
        change(context) { list -> list.filterNot { it.id == id } }
    }

    @Synchronized
    private fun change(context: Context, how: (List<ScheduledMessage>) -> List<ScheduledMessage>) {
        load(context)
        all.value = how(all.value).sortedBy { it.atMs }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY, JSONArray(all.value.map(::encode)).toString())
        }
        ScheduledSender.arm(context)
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        all.value = runCatching {
            val array = JSONArray(stored)
            (0 until array.length()).mapNotNull { runCatching { decode(array.getJSONObject(it)) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private fun encode(m: ScheduledMessage): JSONObject = JSONObject()
        .put("id", m.id)
        .put("account", m.chat.accountId)
        .put("network", m.chat.network.name)
        .put("chat", m.chat.id)
        .put("at", m.atMs)
        .put("body", m.text.body)
        .put("html", m.text.html)
        .put("markdown", m.text.markdown)
        .put("emote", m.text.emote)
        .put(
            "mentions",
            JSONArray(m.mentions.map { JSONObject().put("user", it.userId).put("text", it.text) }),
        )
        .put("replyTo", m.replyTo)
        .put("attempts", m.attempts)
        .put("retryAt", m.retryAtMs)

    private fun decode(o: JSONObject): ScheduledMessage {
        val mentions = o.optJSONArray("mentions") ?: JSONArray()
        return ScheduledMessage(
            id = o.getString("id"),
            chat = ChatRef(o.getString("account"), NetworkKind.valueOf(o.getString("network")), o.getString("chat")),
            atMs = o.getLong("at"),
            text = FormattedText(
                body = o.getString("body"),
                html = o.optString("html").takeIf { o.has("html") && !o.isNull("html") },
                markdown = o.optBoolean("markdown"),
                emote = o.optBoolean("emote"),
            ),
            mentions = (0 until mentions.length()).map {
                val mention = mentions.getJSONObject(it)
                Mention(mention.getString("user"), mention.getString("text"))
            },
            replyTo = o.optString("replyTo").takeIf { o.has("replyTo") && !o.isNull("replyTo") },
            attempts = o.optInt("attempts"),
            retryAtMs = if (o.has("retryAt") && !o.isNull("retryAt")) o.getLong("retryAt") else null,
        )
    }
}

/** Sends scheduled messages when they're due, woken by an alarm. */
object ScheduledSender {
    private const val TAG = "ScheduledSender"
    private val sending = Mutex()

    /** Sets the alarm for the next message due (or clears it when there's none). */
    fun arm(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val wake = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ScheduledSendReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val next = ScheduledMessages.all(context).mapNotNull { it.dueAtMs }.minOrNull()
        if (next == null) {
            alarms.cancel(wake)
            return
        }
        // On time if the user lets the app set exact alarms; else Android may hold it a while.
        if (exactAllowed(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, wake)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, wake)
        }
    }

    /** Scheduled messages go out on the minute (else Android may delay them). */
    fun exactAllowed(context: Context): Boolean =
        context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    /** Sends every message that's due. */
    suspend fun sendDue(app: EstuaryApplication) = sending.withLock {
        val now = System.currentTimeMillis()
        for (message in ScheduledMessages.all(app).filter { (it.dueAtMs ?: Long.MAX_VALUE) <= now }) {
            send(app, message)
        }
    }

    /** Sends [message] now; it's kept for a later try if that fails. */
    suspend fun send(app: EstuaryApplication, message: ScheduledMessage) {
        try {
            val timeline = app.core.get().openTimeline(message.chat)
            try {
                timeline.sendFormatted(message.text, message.replyTo, message.mentions)
            } finally {
                timeline.destroy()
            }
            ScheduledMessages.remove(app, message.id)
        } catch (e: Exception) {
            Log.w(TAG, "a scheduled message wasn't sent", e)
            val attempts = message.attempts + 1
            // A minute, then longer, up to a quarter of an hour.
            val wait = (60_000L shl (attempts - 1).coerceAtMost(4)).coerceAtMost(15 * 60_000L)
            ScheduledMessages.put(
                app,
                message.copy(attempts = attempts, retryAtMs = System.currentTimeMillis() + wait),
            )
        }
    }

    /** Tries a message that gave up again, now. */
    fun retry(context: Context, message: ScheduledMessage) {
        ScheduledMessages.put(context, message.copy(attempts = 0, retryAtMs = System.currentTimeMillis()))
    }
}

/** The alarm for scheduled messages. */
class ScheduledSendReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as EstuaryApplication
        val pending = goAsync()
        app.appScope.launch {
            try {
                ScheduledSender.sendDue(app)
            } finally {
                pending.finish()
            }
        }
    }
}
