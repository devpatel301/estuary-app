package chat.estuary.prefs

import chat.estuary.core.ChatRef
import chat.estuary.core.CoreHolder
import chat.estuary.core.CoreState
import chat.estuary.core.EstuaryCore
import chat.estuary.core.FormattedText
import chat.estuary.core.Mention
import chat.estuary.core.NetworkKind
import chat.estuary.scheduled.ScheduledMessage
import chat.estuary.scheduled.ScheduledMessages
import chat.estuary.scheduled.Wakeups
import chat.estuary.ui.timeline.PollDraft
import chat.estuary.ui.timeline.PollDrafts
import chat.estuary.ui.timeline.PollEnding
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The shared stores read what the Android app wrote with org.json before (the JSON below is in
 * that shape), and keep writing it the same way.
 */
class StoredJsonTest {

    private class MemoryStore(initial: Map<String, String> = emptyMap()) : KeyValueStore {
        val values = initial.toMutableMap<String, Any>()
        override fun contains(key: String) = key in values
        override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
        override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
        override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default
        override fun getString(key: String) = values[key] as? String
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String) = values[key] as? Set<String>
        override fun allStrings() = values.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
        override fun keys() = values.keys.toSet()
        override fun edit(changes: KeyValueStore.Editor.() -> Unit) {
            object : KeyValueStore.Editor {
                override fun putBoolean(key: String, value: Boolean) { values[key] = value }
                override fun putInt(key: String, value: Int) { values[key] = value }
                override fun putFloat(key: String, value: Float) { values[key] = value }
                override fun putString(key: String, value: String) { values[key] = value }
                override fun putStringSet(key: String, value: Set<String>) { values[key] = value }
                override fun remove(key: String) { values.remove(key) }
            }.changes()
        }
    }

    private object NoCore : CoreHolder {
        override suspend fun get(): EstuaryCore = error("no core in this test")
        override val state: StateFlow<CoreState> = MutableStateFlow(CoreState.Starting)
        override val pendingOAuthRedirect: StateFlow<String?> = MutableStateFlow(null)
        override fun deliverOAuthRedirect(url: String) = Unit
        override fun consumeOAuthRedirect(): String? = null
    }

    private class RecordingWakeups : Wakeups {
        val set = mutableListOf<Long?>()
        override fun set(atMs: Long?) { this.set += atMs }
        override val exact = true
    }

    @Test
    fun pollDraftsReadTheAndroidFormat() {
        val stored = MemoryStore(
            mapOf(
                "acc|!room" to """{"question":"Lunch?","answers":["Pizza","Sushi"],"max":1,"disclosed":true,"allowAdd":false,"anonymous":false,"afterHours":24}""",
                "acc|chat@s.whatsapp.net" to """{"question":"Quiz","answers":["a","b","c"],"max":1,"disclosed":false,"allowAdd":true,"anonymous":true,"correct":2,"at":1800000000000}""",
                "acc|bad" to "not json",
            ),
        )
        val drafts = PollDrafts(stored)
        assertEquals(
            PollDraft("Lunch?", listOf("Pizza", "Sushi"), 1, disclosed = true, allowAddAnswers = false, ending = PollEnding.After(24)),
            drafts.get("acc|!room"),
        )
        assertEquals(
            PollDraft("Quiz", listOf("a", "b", "c"), 1, disclosed = false, allowAddAnswers = true, ending = PollEnding.At(1_800_000_000_000), anonymous = true, correct = 2),
            drafts.get("acc|chat@s.whatsapp.net"),
        )
        assertNull(drafts.get("acc|bad"))

        // Written back and read again: the same draft.
        val draft = PollDraft("New", listOf("x"), 2, disclosed = true, allowAddAnswers = false, ending = PollEnding.Never)
        drafts.set("acc|new", draft)
        assertEquals(draft, PollDrafts(stored).get("acc|new"))
        drafts.set("acc|new", null)
        assertNull(stored.getString("acc|new"))
    }

    @Test
    fun scheduledMessagesReadTheAndroidFormat() {
        val json = """[{"id":"1","account":"acc","network":"MATRIX","chat":"!room","at":1800000000000,"body":"hi *there*","html":"hi <em>there</em>","markdown":true,"emote":false,"mentions":[{"user":"@bob:example.org","text":"Bob"}],"replyTo":"${'$'}event","attempts":2,"retryAt":1800000060000},""" +
            """{"id":"2","account":"acc","network":"WHATS_APP","chat":"123@s.whatsapp.net","at":1700000000000,"body":"plain","markdown":false,"emote":false,"mentions":[],"attempts":0}]"""
        val wakeups = RecordingWakeups()
        val scheduled = ScheduledMessages(MemoryStore(mapOf("messages" to json)), NoCore, wakeups)
        val (first, second) = scheduled.flow.value
        assertEquals(
            ScheduledMessage(
                id = "1",
                chat = ChatRef("acc", NetworkKind.MATRIX, "!room"),
                atMs = 1_800_000_000_000,
                text = FormattedText("hi *there*", "hi <em>there</em>", true, false),
                mentions = listOf(Mention("@bob:example.org", "Bob")),
                replyTo = "\$event",
                attempts = 2,
                retryAtMs = 1_800_000_060_000,
            ),
            first,
        )
        assertEquals(ChatRef("acc", NetworkKind.WHATS_APP, "123@s.whatsapp.net"), second.chat)
        assertNull(second.text.html)
        assertNull(second.replyTo)
        assertNull(second.retryAtMs)

        // Changes are written and the next one due is woken for.
        scheduled.remove("2")
        assertEquals(listOf("1"), scheduled.flow.value.map { it.id })
        assertEquals(1_800_000_060_000, wakeups.set.last())
        scheduled.remove("1")
        assertNull(wakeups.set.last())
    }
}
