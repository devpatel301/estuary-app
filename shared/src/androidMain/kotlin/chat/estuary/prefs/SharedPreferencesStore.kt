package chat.estuary.prefs

import android.content.SharedPreferences

/** [KeyValueStore] over Android's SharedPreferences (the files the app has always used). */
class SharedPreferencesStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun contains(key: String) = prefs.contains(key)
    override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
    override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
    override fun getFloat(key: String, default: Float) = prefs.getFloat(key, default)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun getStringSet(key: String): Set<String>? = prefs.getStringSet(key, null)
    override fun allStrings(): Map<String, String> =
        prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    override fun keys(): Set<String> = prefs.all.keys.toSet()

    override fun edit(changes: KeyValueStore.Editor.() -> Unit) {
        val editor = prefs.edit()
        object : KeyValueStore.Editor {
            override fun putBoolean(key: String, value: Boolean) { editor.putBoolean(key, value) }
            override fun putInt(key: String, value: Int) { editor.putInt(key, value) }
            override fun putFloat(key: String, value: Float) { editor.putFloat(key, value) }
            override fun putString(key: String, value: String) { editor.putString(key, value) }
            override fun putStringSet(key: String, value: Set<String>) { editor.putStringSet(key, value) }
            override fun remove(key: String) { editor.remove(key) }
        }.changes()
        editor.apply()
    }
}
