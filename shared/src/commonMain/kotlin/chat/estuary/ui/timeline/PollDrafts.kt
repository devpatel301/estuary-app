package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import chat.estuary.prefs.KeyValueStore
import chat.estuary.prefs.boolean
import chat.estuary.prefs.int
import chat.estuary.prefs.long
import chat.estuary.prefs.string
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A poll being written: what the create-poll dialog keeps when it's closed unsent. */
data class PollDraft(
    val question: String,
    val answers: List<String>,
    val maxSelections: Int,
    val disclosed: Boolean,
    val allowAddAnswers: Boolean,
    val ending: PollEnding,
    val anonymous: Boolean = false,
    /** A quiz: the index of its right answer. */
    val correct: Int? = null,
)

/** When a new WhatsApp poll closes: never, some hours after it's sent, or at a set time. */
sealed interface PollEnding {
    data object Never : PollEnding
    data class After(val hours: Int) : PollEnding
    data class At(val epochMs: Long) : PollEnding
}

/**
 * Unsent polls by chat (CreatePollDialog's `draftKey`, the same keys as [Drafts]), kept across
 * restarts like message drafts and shown in the chat list the same way. One JSON object per
 * poll, as the Android app has always kept them.
 */
class PollDrafts(private val stored: KeyValueStore) {

    /** Compose state: every chat row reads it, without a collector of its own. */
    private var all by mutableStateOf(
        stored.allStrings().mapNotNull { (key, json) -> decode(json)?.let { key to it } }.toMap(),
    )

    /** Every chat's, by key; read in composition, it updates as they change. */
    val current: Map<String, PollDraft> get() = all

    fun get(key: String): PollDraft? = all[key]

    /** Keeps [draft] for [key]; `null` removes it. */
    fun set(key: String, draft: PollDraft?) {
        all = if (draft == null) all - key else all + (key to draft)
        stored.edit { if (draft == null) remove(key) else putString(key, encode(draft)) }
    }

    private fun encode(d: PollDraft): String = buildJsonObject {
        put("question", d.question)
        put("answers", JsonArray(d.answers.map(::JsonPrimitive)))
        put("max", d.maxSelections)
        put("disclosed", d.disclosed)
        put("allowAdd", d.allowAddAnswers)
        put("anonymous", d.anonymous)
        d.correct?.let { put("correct", it) }
        when (val e = d.ending) {
            PollEnding.Never -> Unit
            is PollEnding.After -> put("afterHours", e.hours)
            is PollEnding.At -> put("at", e.epochMs)
        }
    }.toString()

    private fun decode(json: String): PollDraft? = runCatching {
        val o = Json.parseToJsonElement(json).jsonObject
        PollDraft(
            question = o.string("question").orEmpty(),
            answers = o.getValue("answers").jsonArray.map { it.jsonPrimitive.content },
            maxSelections = o.int("max") ?: 1,
            disclosed = o.boolean("disclosed") ?: true,
            allowAddAnswers = o.boolean("allowAdd") ?: false,
            ending = o.int("afterHours")?.let { PollEnding.After(it) }
                ?: o.long("at")?.let { PollEnding.At(it) }
                ?: PollEnding.Never,
            anonymous = o.boolean("anonymous") ?: false,
            correct = o.int("correct"),
        )
    }.getOrNull()
}
