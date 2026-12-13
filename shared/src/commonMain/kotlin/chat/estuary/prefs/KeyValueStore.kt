package chat.estuary.prefs

/**
 * A small persistent key-value store for preferences: SharedPreferences on Android
 * ([SharedPreferencesStore]), a properties file on the desktop ([PropertiesFileStore]).
 */
interface KeyValueStore {
    operator fun contains(key: String): Boolean
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getInt(key: String, default: Int): Int
    fun getFloat(key: String, default: Float): Float
    fun getString(key: String): String?
    fun getStringSet(key: String): Set<String>?

    /** Every string value, by key (stores that keep one entry per item: drafts). */
    fun allStrings(): Map<String, String>

    /** Every key in the store. */
    fun keys(): Set<String>

    /** Makes [changes] together; they're saved in the background. */
    fun edit(changes: Editor.() -> Unit)

    interface Editor {
        fun putBoolean(key: String, value: Boolean)
        fun putInt(key: String, value: Int)
        fun putFloat(key: String, value: Float)
        fun putString(key: String, value: String)
        fun putStringSet(key: String, value: Set<String>)
        fun remove(key: String)
    }
}
