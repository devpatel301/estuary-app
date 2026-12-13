package chat.estuary.ui.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import chat.estuary.core.ChatRef
import chat.estuary.prefs.KeyValueStore

/**
 * Unsent messages, by chat (and thread, see [key]): the text in [texts], and its formatting
 * (HTML, see RichComposer.kt) in [formatting] when it has any. Kept on the device. From
 * [chat.estuary.app.AppServices.drafts].
 */
class Drafts(private val texts: KeyValueStore, private val formatting: KeyValueStore) {

    /** Compose state: every chat row reads it, without a collector of its own. */
    private var all by mutableStateOf(texts.allStrings())

    /** Every chat's, by key; read in composition, it updates as they change. */
    val current: Map<String, String> get() = all

    fun get(key: String): String = all[key].orEmpty()

    /** The draft's formatting (HTML), if it's formatted. */
    fun html(key: String): String? = formatting.getString(key)

    /**
     * Keeps [text] as the draft, with [html] its formatting if it has any. Setting only the text
     * (e.g. text shared to the chat added to it) drops the formatting kept before.
     */
    fun set(key: String, text: String, html: String? = null) {
        val kept = html?.takeIf { text.isNotBlank() }
        if (formatting.getString(key) != kept) {
            formatting.edit { if (kept == null) remove(key) else putString(key, kept) }
        }
        if (all[key].orEmpty() == text) return
        all = if (text.isBlank()) all - key else all + (key to text)
        texts.edit { if (text.isBlank()) remove(key) else putString(key, text) }
    }

    companion object {
        /** A chat's draft key; [thread]: a thread's (its root event id). */
        fun key(chat: ChatRef, thread: String? = null) = "${chat.accountId}|${chat.id}" + (thread?.let { "|$it" } ?: "")
    }
}
