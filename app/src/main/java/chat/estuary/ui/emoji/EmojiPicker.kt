package chat.estuary.ui.emoji

import android.icu.lang.UCharacter
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.onFocusChanged
import java.util.Locale
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.EmojiSupportMatch
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.edit
import chat.estuary.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.emoji2.emojipicker.R as PickerR

/*
 * The emoji picker: androidx emoji2's emoji lists (kept up to date with each Unicode release, with
 * skin-tone and gender variants), drawn with the phone's own emoji font. Emoji the font can't show
 * are left out. (The library's own picker view draws emoji into small bitmaps and scales them up,
 * which looks blurry.)
 */

/** One emoji and, if it has any, all its versions (skin tones, genders), itself first. */
class EmojiItem(val emoji: String, val variants: List<String>) {
    /** Lowercase words to search by: its Unicode name ("grinning face"), a flag's country. */
    val name: String by lazy { emojiName(emoji) }
}

/**
 * The words an emoji is found by, from Android's Unicode data (no data of our own): the names of
 * its characters, without joiners and skin tones; for a flag, its country in English and in the
 * phone's language.
 */
private fun emojiName(emoji: String): String {
    val points = emoji.codePoints().toArray()
    if (points.size == 2 && points.all { it in 0x1F1E6..0x1F1FF }) {
        val code = points.map { 'A' + (it - 0x1F1E6) }.joinToString("")
        val country = Locale.Builder().setRegion(code).build()
        return "flag ${country.getDisplayCountry(Locale.ENGLISH)} ${country.displayCountry} $code".lowercase()
    }
    return points
        .filter { it != 0x200D && it != 0xFE0F && it !in 0x1F3FB..0x1F3FF && it != 0x20E3 }
        .mapNotNull { runCatching { UCharacter.getName(it) }.getOrNull() }
        .joinToString(" ")
        .lowercase()
}

/** Whether every word typed appears in [EmojiItem.name]. */
private fun EmojiItem.matches(words: List<String>) = words.all { it in name }

/** The search box over emoji (and custom emoji). */
@Composable
fun EmojiSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier, onFocusChange: (Boolean) -> Unit = {}) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        placeholder = { Text(stringResource(R.string.emoji_search)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Default.Close, stringResource(R.string.emoji_search_clear)) } }
        } else {
            null
        },
        singleLine = true,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .heightIn(min = 48.dp)
            .onFocusChanged { onFocusChange(it.isFocused) },
    )
}

class EmojiCategory(@StringRes val name: Int, @DrawableRes val icon: Int, val emojis: List<EmojiItem>)

@SuppressLint("PrivateResource")
private val CATEGORIES = listOf(
    Triple(PickerR.raw.emoji_category_emotions, PickerR.string.emoji_category_emotions, PickerR.drawable.gm_filled_emoji_emotions_vd_theme_24),
    // The gender-inclusive list (Android 12 and later have these emoji).
    Triple(PickerR.raw.emoji_category_people_gender_inclusive, PickerR.string.emoji_category_people, PickerR.drawable.gm_filled_emoji_people_vd_theme_24),
    Triple(PickerR.raw.emoji_category_animals_nature, PickerR.string.emoji_category_animals_nature, PickerR.drawable.gm_filled_emoji_nature_vd_theme_24),
    Triple(PickerR.raw.emoji_category_food_drink, PickerR.string.emoji_category_food_drink, PickerR.drawable.gm_filled_emoji_food_beverage_vd_theme_24),
    Triple(PickerR.raw.emoji_category_travel_places, PickerR.string.emoji_category_travel_places, PickerR.drawable.gm_filled_emoji_transportation_vd_theme_24),
    Triple(PickerR.raw.emoji_category_activity, PickerR.string.emoji_category_activity, PickerR.drawable.gm_filled_emoji_events_vd_theme_24),
    Triple(PickerR.raw.emoji_category_objects, PickerR.string.emoji_category_objects, PickerR.drawable.gm_filled_emoji_objects_vd_theme_24),
    Triple(PickerR.raw.emoji_category_symbols, PickerR.string.emoji_category_symbols, PickerR.drawable.gm_filled_emoji_symbols_vd_theme_24),
    Triple(PickerR.raw.emoji_category_flags, PickerR.string.emoji_category_flags, PickerR.drawable.gm_filled_flag_vd_theme_24),
)

/** The emoji lists, read once per process. */
object EmojiData {
    @Volatile
    var loaded: List<EmojiCategory>? = null
        private set

    suspend fun load(context: Context): List<EmojiCategory> = loaded ?: withContext(Dispatchers.IO) {
        val paint = Paint()
        CATEGORIES.map { (raw, name, icon) ->
            val emojis = context.resources.openRawResource(raw).bufferedReader().useLines { lines ->
                lines.mapNotNull { line ->
                    val forms = line.split(',').map(String::trim).filter(String::isNotEmpty)
                    val base = forms.firstOrNull()?.takeIf(paint::hasGlyph) ?: return@mapNotNull null
                    val others = forms.drop(1).distinct().filter { it != base && paint.hasGlyph(it) }
                    EmojiItem(base, if (others.isEmpty()) emptyList() else listOf(base) + others)
                }.toList()
            }
            EmojiCategory(name, icon, emojis)
        }.also { categories ->
            val all = categories.flatMap { it.emojis }
            Log.i("EmojiData", "${all.size} emoji, ${all.count { it.variants.isNotEmpty() }} with other versions")
            loaded = categories
        }
    }
}

/** Recently used emoji, the version (skin tone, …) chosen for each emoji, and the default tone. */
class EmojiPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("emoji", Context.MODE_PRIVATE)

    fun recent(): List<String> = prefs.getString(KEY_RECENT, "").orEmpty().split('\n').filter(String::isNotEmpty)

    fun used(emoji: String) {
        val list = (listOf(emoji) + recent().filter { it != emoji }).take(MAX_RECENT)
        prefs.edit { putString(KEY_RECENT, list.joinToString("\n")) }
    }

    fun variant(base: String): String? = prefs.getString("v:$base", null)

    fun setVariant(base: String, chosen: String) = prefs.edit { putString("v:$base", chosen) }

    /** The default skin tone: 0 for none, else 1 (light) to 5 (dark), an index into [SKIN_TONES] + 1. */
    fun skinTone(): Int = prefs.getInt(KEY_SKIN_TONE, 0).coerceIn(0, SKIN_TONES.size)

    /** Sets the default tone; it then applies to every emoji (choices made for single emoji are dropped). */
    fun setSkinTone(tone: Int) = prefs.edit {
        prefs.all.keys.filter { it.startsWith("v:") }.forEach { remove(it) }
        putInt(KEY_SKIN_TONE, tone.coerceIn(0, SKIN_TONES.size))
    }

    // --- Quick reactions (the six offered first when reacting) ---

    /** Whether the quick reactions are the user's own six, or the most used ones. */
    fun reactionsByUse(): Boolean = prefs.getBoolean(KEY_REACTIONS_BY_USE, false)

    fun setReactionsByUse(byUse: Boolean) = prefs.edit { putBoolean(KEY_REACTIONS_BY_USE, byUse) }

    /** The user's six (WhatsApp's set until changed). */
    fun customReactions(): List<String> {
        val stored = prefs.getString(KEY_REACTIONS, null)?.split('\n')?.filter(String::isNotEmpty).orEmpty()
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
        prefs.getString(KEY_REACTION_SCORES, "").orEmpty().split('\n').mapNotNull { line ->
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

/** At most this many search results. */
private const val MAX_RESULTS = 120

/** The skin tone modifiers, light to dark (U+1F3FB to U+1F3FF). */
val SKIN_TONES = listOf("🏻", "🏼", "🏽", "🏾", "🏿")

private const val VARIATION_SELECTOR = "️"

private fun withoutTones(emoji: String) =
    SKIN_TONES.fold(emoji.replace(VARIATION_SELECTOR, "")) { text, tone -> text.replace(tone, "") }

/**
 * [item] in skin tone [tone] (see [EmojiPrefs.skinTone]): the version that is the same emoji with
 * only that tone (every person in it, for several), or `null` if it has none.
 */
private fun toned(item: EmojiItem, tone: Int): String? {
    if (tone == 0 || item.variants.isEmpty()) return null
    val modifier = SKIN_TONES[tone - 1]
    val plain = withoutTones(item.emoji)
    return item.variants.firstOrNull { version ->
        modifier in version &&
            SKIN_TONES.none { it != modifier && it in version } &&
            withoutTones(version) == plain
    }
}

/** Emoji as the phone's emoji font draws them (no EmojiCompat replacement). */
private val EMOJI_STYLE = TextStyle(fontSize = 28.sp, platformStyle = PlatformTextStyle(emojiSupportMatch = EmojiSupportMatch.None))

/**
 * Every emoji by category, with Recent first and a row of category icons to jump between them.
 * Tap to pick; long-press one with a dot for its other versions (the choice is remembered).
 */
@SuppressLint("PrivateResource")
@Composable
fun EmojiGrid(
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    /** The search, when someone else shows the box (the composer's panel); `null`: a box of its own. */
    query: String? = null,
) {
    val context = LocalContext.current
    var ownQuery by rememberSaveable { mutableStateOf("") }
    val search = (query ?: ownQuery).trim().lowercase()
    val categories by produceState(EmojiData.loaded) { value = EmojiData.load(context) }
    val prefs = remember { EmojiPrefs(context) }
    // Taken when the grid opens, so it doesn't reshuffle while picking.
    val shownRecent = remember { prefs.recent() }
    val tone = remember { prefs.skinTone() }
    // Versions chosen in this session (the rest come from prefs).
    val chosen = remember { mutableStateMapOf<String, String>() }
    val grid = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val pick = { emoji: String ->
        prefs.used(emoji)
        onPick(emoji)
    }
    val list = categories
    if (list == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    // Every version of every emoji, to its emoji (for Recent).
    val byVersion = remember(list) {
        buildMap {
            list.forEach { category ->
                category.emojis.forEach { item ->
                    put(item.emoji, item)
                    item.variants.forEach { put(it, item) }
                }
            }
        }
    }
    // Where each section starts in the grid (its title), for the icons.
    val sections = remember(list, shownRecent) {
        var index = 0
        buildList {
            if (shownRecent.isNotEmpty()) {
                add(Triple(PickerR.drawable.quantum_gm_ic_access_time_filled_vd_theme_24, PickerR.string.emoji_category_recent, index))
                index += 1 + shownRecent.size
            }
            list.forEach { category ->
                add(Triple(category.icon, category.name, index))
                index += 1 + category.emojis.size
            }
        }
    }
    val current by remember(sections) {
        derivedStateOf { sections.indexOfLast { it.third <= grid.firstVisibleItemIndex }.coerceAtLeast(0) }
    }
    val colors = MaterialTheme.colorScheme
    val shownOf = { item: EmojiItem -> chosen[item.emoji] ?: prefs.variant(item.emoji) ?: toned(item, tone) ?: item.emoji }
    Column(modifier) {
        if (query == null) EmojiSearchField(ownQuery, { ownQuery = it })
        if (search.isNotEmpty()) {
            // Search results instead of the categories.
            val words = search.split(' ').filter(String::isNotEmpty)
            val found = remember(list, search) {
                list.asSequence().flatMap { it.emojis }.filter { it.matches(words) }.take(MAX_RESULTS).toList()
            }
            if (found.isEmpty()) {
                Text(
                    stringResource(R.string.emoji_search_none),
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(44.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier.weight(1f),
            ) {
                itemsIndexed(found, key = { i, _ -> "s$i" }) { _, item ->
                    EmojiCell(
                        shownOf(item),
                        item.variants,
                        onPick = pick,
                        onVariant = { version ->
                            chosen[item.emoji] = version
                            prefs.setVariant(item.emoji, version)
                            pick(version)
                        },
                    )
                }
            }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
            sections.forEachIndexed { i, (icon, name, start) ->
                IconButton(onClick = { scope.launch { grid.scrollToItem(start) } }, modifier = Modifier.size(40.dp)) {
                    Icon(
                        painterResource(icon),
                        contentDescription = stringResource(name),
                        tint = if (i == current) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        HorizontalDivider()
        LazyVerticalGrid(
            columns = GridCells.Adaptive(44.dp),
            state = grid,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier = Modifier.weight(1f),
        ) {
            fun title(key: String, @StringRes name: Int) = item(key = key, span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(name),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp, top = 10.dp, bottom = 4.dp),
                )
            }
            if (shownRecent.isNotEmpty()) {
                title("recent", PickerR.string.emoji_category_recent)
                itemsIndexed(shownRecent, key = { i, _ -> "r$i" }) { _, emoji ->
                    // Its other versions too (long-press), found through any of its versions.
                    val item = byVersion[emoji]
                    EmojiCell(
                        emoji,
                        item?.variants.orEmpty(),
                        onPick = pick,
                        onVariant = { version ->
                            if (item != null) {
                                chosen[item.emoji] = version
                                prefs.setVariant(item.emoji, version)
                            }
                            pick(version)
                        },
                    )
                }
            }
            list.forEachIndexed { c, category ->
                title("c$c", category.name)
                itemsIndexed(category.emojis, key = { i, _ -> "c$c-$i" }) { _, item ->
                    val shown = chosen[item.emoji] ?: prefs.variant(item.emoji) ?: toned(item, tone) ?: item.emoji
                    EmojiCell(
                        shown,
                        item.variants,
                        onPick = pick,
                        onVariant = { version ->
                            chosen[item.emoji] = version
                            prefs.setVariant(item.emoji, version)
                            pick(version)
                        },
                    )
                }
            }
        }
    }
}

/** One emoji; long-press shows its other versions above it. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun EmojiCell(emoji: String, variants: List<String>, onPick: (String) -> Unit, onVariant: (String) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val versions = stringResource(R.string.emoji_skin_tones)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .aspectRatio(1f)
            .clip(CircleShape)
            .combinedClickable(
                onClick = { onPick(emoji) },
                onLongClick = if (variants.isNotEmpty()) {
                    { choosing = true }
                } else {
                    null
                },
                onLongClickLabel = if (variants.isNotEmpty()) versions else null,
            )
            .semantics { contentDescription = emoji },
    ) {
        Text(emoji, style = EMOJI_STYLE, maxLines = 1)
        if (variants.isNotEmpty()) {
            // Like Gboard: a corner mark for emoji with more versions.
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(5.dp)
                    .size(4.dp)
                    .background(colors.outline, CircleShape),
            )
        }
        if (choosing) {
            Popup(
                popupPositionProvider = AboveAnchor,
                onDismissRequest = { choosing = false },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerHighest,
                    shadowElevation = 6.dp,
                    tonalElevation = 3.dp,
                ) {
                    FlowRow(
                        maxItemsInEachRow = 6,
                        modifier = Modifier.padding(6.dp),
                    ) {
                        variants.forEach { version ->
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .combinedClickable(onClick = {
                                        choosing = false
                                        onVariant(version)
                                    }),
                            ) {
                                Text(version, style = EMOJI_STYLE, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Puts a popup centred above its anchor (below it if there's no room above). */
private object AboveAnchor : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val above = anchorBounds.top - popupContentSize.height
        return IntOffset(x, if (above >= 0) above else anchorBounds.bottom)
    }
}
