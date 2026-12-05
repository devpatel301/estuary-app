package chat.estuary.updates

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** The user's answer about sharing usage numbers with Estuary's server. */
enum class UsageChoice { Share, DontShare }

/** A published release, as the server describes it. */
data class Release(
    val version: String,
    val code: Int,
    /** Size of the APK in bytes. */
    val size: Long,
    /** SHA-256 of the APK, hex. */
    val sha256: String,
    val url: String,
    /** What's new, in Markdown. */
    val notes: String,
    /** `YYYY-MM-DD`. */
    val published: String,
    /** Smaller downloads: patches to this release from earlier ones' APKs. */
    val patches: List<Patch> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("code", code)
        .put("size", size)
        .put("sha256", sha256)
        .put("url", url)
        .put("notes", notes)
        .put("published", published)
        .put("patches", JSONArray().apply { patches.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(json: JSONObject) = Release(
            version = json.getString("version"),
            code = json.getInt("code"),
            size = json.getLong("size"),
            sha256 = json.getString("sha256"),
            url = json.getString("url"),
            notes = json.optString("notes"),
            published = json.optString("published"),
            patches = json.optJSONArray("patches")?.let { array ->
                (0 until array.length()).mapNotNull { runCatching { Patch.fromJson(array.getJSONObject(it)) }.getOrNull() }
            }.orEmpty(),
        )

        fun listFromJson(array: JSONArray?): List<Release> =
            if (array == null) emptyList() else (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
    }
}

/**
 * A zstd patch (`zstd --patch-from`) that turns the APK of release [fromCode] into this one: for
 * a phone whose installed APK has SHA-256 [fromSha256] (the published one, not a local build).
 */
data class Patch(
    val fromCode: Int,
    val fromSha256: String,
    val size: Long,
    val sha256: String,
    val url: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("from_code", fromCode)
        .put("from_sha256", fromSha256)
        .put("size", size)
        .put("sha256", sha256)
        .put("url", url)

    companion object {
        fun fromJson(json: JSONObject) = Patch(
            fromCode = json.getInt("from_code"),
            fromSha256 = json.getString("from_sha256"),
            size = json.getLong("size"),
            sha256 = json.getString("sha256"),
            url = json.getString("url"),
        )
    }
}

/** What the update checks keep between runs (their own SharedPreferences, never backed up). */
class UpdateStore(context: Context) {
    private val stored = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    /** `null` until the user has answered (nothing is sent before). */
    var choice: UsageChoice?
        get() = stored.getString(KEY_CHOICE, null)?.let { name -> UsageChoice.entries.firstOrNull { it.name == name } }
        set(value) = stored.edit { if (value == null) remove(KEY_CHOICE) else putString(KEY_CHOICE, value.name) }

    /** The random install id, made when the user chose to share; `null` otherwise. */
    var installId: String?
        get() = stored.getString(KEY_ID, null)
        set(value) = stored.edit { if (value == null) remove(KEY_ID) else putString(KEY_ID, value) }

    /** An id whose report the server should still delete (opting out while offline). */
    var forgetId: String?
        get() = stored.getString(KEY_FORGET, null)
        set(value) = stored.edit { if (value == null) remove(KEY_FORGET) else putString(KEY_FORGET, value) }

    var lastCheckMs: Long
        get() = stored.getLong(KEY_LAST_CHECK, 0)
        set(value) = stored.edit { putLong(KEY_LAST_CHECK, value) }

    /** The version code whose "what's new" was shown (or skipped, on a fresh install). */
    var whatsNewSeen: Int
        get() = stored.getInt(KEY_WHATS_NEW, -1)
        set(value) = stored.edit { putInt(KEY_WHATS_NEW, value) }

    /** The newest version code the user put off ("Later"): no banner until a newer one. */
    var dismissedCode: Int
        get() = stored.getInt(KEY_DISMISSED, 0)
        set(value) = stored.edit { putInt(KEY_DISMISSED, value) }

    /** The newest version code a notification was shown for. */
    var notifiedCode: Int
        get() = stored.getInt(KEY_NOTIFIED, 0)
        set(value) = stored.edit { putInt(KEY_NOTIFIED, value) }

    /** The releases from the last check, newest first. */
    var releases: List<Release>
        get() = runCatching { Release.listFromJson(JSONArray(stored.getString(KEY_RELEASES, "[]"))) }.getOrDefault(emptyList())
        set(value) = stored.edit { putString(KEY_RELEASES, JSONArray(value.map { it.toJson() }).toString()) }

    private companion object {
        const val KEY_CHOICE = "usage_choice"
        const val KEY_ID = "install_id"
        const val KEY_FORGET = "forget_id"
        const val KEY_LAST_CHECK = "last_check_ms"
        const val KEY_WHATS_NEW = "whats_new_seen"
        const val KEY_DISMISSED = "dismissed_code"
        const val KEY_NOTIFIED = "notified_code"
        const val KEY_RELEASES = "releases"
    }
}
