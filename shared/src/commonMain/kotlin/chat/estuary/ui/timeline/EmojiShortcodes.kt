package chat.estuary.ui.timeline

import chat.estuary.resources.Res
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An emoji and the :shortcode: it was found by. */
data class StandardEmoji(val emoji: String, val shortcode: String)

/**
 * The :shortcodes: of standard emoji (GitHub's names: ":joy:", ":+1:", ":thinking:"), from
 * `files/emoji/shortcodes.tsv` (tools/gen_shortcodes.py), read the first time they're needed.
 */
object EmojiShortcodes {
    private val lock = Mutex()
    private var table: List<Pair<String, List<String>>>? = null

    private suspend fun table(): List<Pair<String, List<String>>> = lock.withLock {
        table ?: parse(Res.readBytes("files/emoji/shortcodes.tsv").decodeToString()).also { table = it }
    }

    /** Emoji with a shortcode containing [query]: those starting with it first, shorter first. */
    suspend fun search(query: String, limit: Int = 20): List<StandardEmoji> = search(table(), query, limit)

    internal fun search(table: List<Pair<String, List<String>>>, query: String, limit: Int): List<StandardEmoji> {
        val wanted = query.lowercase()
        val starts = ArrayList<StandardEmoji>()
        val contains = ArrayList<StandardEmoji>()
        for ((emoji, codes) in table) {
            val start = codes.filter { it.startsWith(wanted) }.minByOrNull { it.length }
            if (start != null) {
                starts += StandardEmoji(emoji, start)
                continue
            }
            codes.firstOrNull { wanted in it }?.let { contains += StandardEmoji(emoji, it) }
        }
        return (starts.sortedBy { it.shortcode.length } + contains.sortedBy { it.shortcode.length }).take(limit)
    }

    internal fun parse(text: String): List<Pair<String, List<String>>> = text.lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab <= 0) null else line.substring(0, tab) to line.substring(tab + 1).split(' ').filter { it.isNotEmpty() }
        }
        .toList()
}
