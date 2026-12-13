package chat.estuary.ui.timeline

/**
 * A web link found in text: where it is, as written, and the address to open (`https://` added
 * when it was written without one).
 */
internal data class WebLink(val range: IntRange, val raw: String, val url: String)

/**
 * The web links in [text]: ones with `http://`, `https://` or `www.`, and bare domains such as
 * `example.com` or `estuary.devs.surf/privacy` (like WhatsApp and Telegram show them).
 *
 * A bare domain needs a real top-level domain, so `e.g.` or `1.5` aren't links. Endings that are
 * also common file types (`main.rs`, `notes.md`, `setup.py`) count only with a path after them,
 * and word-like new endings (`.world`, `.live`) only in lower case, so a missing space after a
 * full stop ("the end.Today") isn't a link. Addresses in emails and Matrix IDs
 * (`alice@example.com`, `@alice:example.org`) aren't taken apart.
 */
internal fun findWebLinks(text: String): List<WebLink> {
    val links = ArrayList<WebLink>()
    for (match in URL.findAll(text)) {
        val raw = match.value
        val url = if (raw.startsWith("www.", ignoreCase = true)) "https://$raw" else raw
        links += WebLink(match.range, raw, url)
    }
    if (!text.contains('.')) return links
    for (match in BARE_DOMAIN.findAll(text)) {
        if (links.any { it.range.first <= match.range.last && match.range.first <= it.range.last }) continue
        val tld = match.groupValues[1]
        val hasPath = match.groupValues[2].isNotEmpty()
        if (!isLinkableTld(tld, hasPath)) continue
        links += WebLink(match.range, match.value, "https://${match.value}")
    }
    links.sortBy { it.range.first }
    return links
}

private fun isLinkableTld(tld: String, hasPath: Boolean): Boolean {
    val lower = tld.lowercase()
    return when {
        lower in FILE_LIKE_TLDS -> hasPath
        lower.length == 2 -> lower in COUNTRY_TLDS
        lower in CLASSIC_TLDS -> true
        // Word-like endings: written in lower case, as addresses are.
        lower in NEW_TLDS -> tld == lower
        else -> false
    }
}

/** Web links with a scheme or `www.`, without trailing punctuation. */
private val URL = Regex("""\b(?:https?://|www\.)[^\s<>"]+[^\s<>"'.,;:!?)\]}]""", RegexOption.IGNORE_CASE)

/**
 * `label.label.tld[:port][/path]`, not inside a longer word, email address, path or Matrix ID.
 * Group 1: the top-level domain; group 2: the port and path, if any.
 */
private val BARE_DOMAIN = Regex(
    """(?<![\w@.\-/:#%+=~&])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+([a-z]{2,24})(?![\w@-])""" +
        """((?::\d{1,5})?(?:[/?#](?:[^\s<>"]*[^\s<>"'.,;:!?)\]}])?)?)""",
    RegexOption.IGNORE_CASE,
)

/** Endings that are also everyday file types: links only with a path (`docs.rs/serde`). */
private val FILE_LIKE_TLDS = setOf("py", "rs", "md", "sh", "pl", "ps", "so", "cc", "zip", "mov")

private val CLASSIC_TLDS = setOf(
    "com", "org", "net", "edu", "gov", "mil", "int", "info", "biz", "name", "pro", "aero", "coop",
    "mobi", "asia", "tel", "travel", "jobs", "xxx", "xyz", "app", "dev", "ai",
)

private val NEW_TLDS = setOf(
    "academy", "agency", "art", "blog", "cafe", "center", "chat", "city", "cloud", "club",
    "community", "company", "design", "digital", "email", "events", "fun", "game", "games",
    "global", "group", "guru", "help", "host", "icu", "inc", "ink", "land", "link", "live", "ltd",
    "media", "money", "network", "news", "one", "online", "page", "photo", "photos", "pics", "place",
    "plus", "press", "pub", "run", "school", "science", "services", "shop", "site", "social",
    "software", "solutions", "space", "store", "stream", "studio", "support", "surf", "systems",
    "team", "tech", "tips", "today", "tools", "top", "tube", "video", "vip", "watch", "website",
    "wiki", "win", "work", "works", "world", "zone",
)

/** Two-letter country endings (ISO 3166 plus `eu`, `uk`, `ac`, `su`). */
private val COUNTRY_TLDS = """
    ac ad ae af ag ai al am ao aq ar as at au aw ax az ba bb bd be bf bg bh bi bj bm bn bo br bs bt
    bw by bz ca cc cd cf cg ch ci ck cl cm cn co cr cu cv cw cx cy cz de dj dk dm do dz ec ee eg er
    es et eu fi fj fk fm fo fr ga gd ge gf gg gh gi gl gm gn gp gq gr gs gt gu gw gy hk hm hn hr ht
    hu id ie il im in io iq ir is it je jm jo jp ke kg kh ki km kn kp kr kw ky kz la lb lc li lk lr
    ls lt lu lv ly ma mc md me mg mh mk ml mm mn mo mp mq mr ms mt mu mv mw mx my mz na nc ne nf ng
    ni nl no np nr nu nz om pa pe pf pg ph pk pl pm pn pr ps pt pw py qa re ro rs ru rw sa sb sc sd
    se sg sh si sk sl sm sn so sr ss st su sv sx sy sz tc td tf tg th tj tk tl tm tn to tr tt tv tw
    tz ua ug uk us uy uz va vc ve vg vi vn vu wf ws ye yt za zm zw
""".trim().split(Regex("""\s+""")).toSet()
