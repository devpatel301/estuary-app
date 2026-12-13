package chat.estuary.ui.emoji

import chat.estuary.prefs.KeyValueStore

/** Skin tone modifiers, light to dark. */
val SKIN_TONES = listOf("🏻", "🏼", "🏽", "🏾", "🏿")

/** Recently used emoji, the version (skin tone, …) chosen for each emoji, and the default tone. */
class EmojiPrefs(private val prefs: KeyValueStore) {

    fun recent(): List<String> = prefs.getString(KEY_RECENT).orEmpty().split('\n').filter(String::isNotEmpty)

    fun used(emoji: String) {
        val list = (listOf(emoji) + recent().filter { it != emoji }).take(MAX_RECENT)
        prefs.edit { putString(KEY_RECENT, list.joinToString("\n")) }
    }

    fun variant(base: String): String? = prefs.getString("v:$base")

    fun setVariant(base: String, chosen: String) = prefs.edit { putString("v:$base", chosen) }

    /** Every version chosen so far, by emoji (read once when the picker opens). */
    fun variants(): Map<String, String> = prefs.allStrings().mapNotNull { (key, value) ->
        if (key.startsWith("v:")) key.substring(2) to value else null
    }.toMap()

    /** The default skin tone: 0 for none, else 1 (light) to 5 (dark), an index into [SKIN_TONES] + 1. */
    fun skinTone(): Int = prefs.getInt(KEY_SKIN_TONE, 0).coerceIn(0, SKIN_TONES.size)

    /** Sets the default tone; it then applies to every emoji (choices made for single emoji are dropped). */
    fun setSkinTone(tone: Int) = prefs.edit {
        prefs.allStrings().keys.filter { it.startsWith("v:") }.forEach { remove(it) }
        putInt(KEY_SKIN_TONE, tone.coerceIn(0, SKIN_TONES.size))
    }

    // --- Quick reactions (the six offered first when reacting) ---

    /** Whether the quick reactions are the user's own six, or the most used ones. */
    fun reactionsByUse(): Boolean = prefs.getBoolean(KEY_REACTIONS_BY_USE, false)

    fun setReactionsByUse(byUse: Boolean) = prefs.edit { putBoolean(KEY_REACTIONS_BY_USE, byUse) }

    /** The user's six (WhatsApp's set until changed). */
    fun customReactions(): List<String> {
        val stored = prefs.getString(KEY_REACTIONS)?.split('\n')?.filter(String::isNotEmpty).orEmpty()
        return (stored + DEFAULT_REACTIONS).distinct().take(DEFAULT_REACTIONS.size)
    }

    fun setCustomReaction(index: Int, emoji: String) {
        val list = customReactions().toMutableList()
        if (index !in list.indices) return
        // Already among them: the two swap places.
        val other = list.indexOf(emoji)
        if (other >= 0) list[other] = list[index]
        list[index] = emoji
        prefs.edit { putString(KEY_REACTIONS, list.joinToString("\n")) }
    }

    /**
     * Counts a reaction the user gave. Each use adds 1 to its score and fades all scores a little,
     * so recent favourites rise and old ones drift down; only the top few are kept.
     */
    fun usedReaction(emoji: String) {
        val scores = reactionScores().mapValues { it.value * REACTION_DECAY }.toMutableMap()
        scores[emoji] = (scores[emoji] ?: 0.0) + 1.0
        val kept = scores.entries.filter { it.value >= 0.05 }.sortedByDescending { it.value }.take(24)
        prefs.edit { putString(KEY_REACTION_SCORES, kept.joinToString("\n") { "${it.key}\t${it.value}" }) }
    }

    /** The six quick reactions: the user's own, or the most used topped up with theirs. */
    fun quickReactions(): List<String> {
        val custom = customReactions()
        if (!reactionsByUse()) return custom
        val used = reactionScores().entries.sortedByDescending { it.value }.map { it.key }
        return (used + custom).distinct().take(DEFAULT_REACTIONS.size)
    }

    private fun reactionScores(): Map<String, Double> =
        prefs.getString(KEY_REACTION_SCORES).orEmpty().split('\n').mapNotNull { line ->
            val (emoji, score) = line.split('\t').takeIf { it.size == 2 } ?: return@mapNotNull null
            score.toDoubleOrNull()?.let { emoji to it }
        }.toMap()

    companion object {
        /** The quick reactions until the user picks their own. */
        val DEFAULT_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")
        private const val REACTION_DECAY = 0.9
        private const val KEY_REACTIONS = "reactions"
        private const val KEY_REACTIONS_BY_USE = "reactions_by_use"
        private const val KEY_REACTION_SCORES = "reaction_scores"
        private const val KEY_RECENT = "recent"
        private const val KEY_SKIN_TONE = "skin_tone"
        private const val MAX_RECENT = 32
    }
}
