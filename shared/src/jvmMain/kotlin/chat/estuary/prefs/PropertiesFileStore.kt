package chat.estuary.prefs

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * [KeyValueStore] in a properties file, for the desktop. Values are kept as text; a set is its
 * members joined by [SEPARATOR] (a control character nobody types). Saved whole, atomically, on
 * every [edit] (preference files are small).
 */
class PropertiesFileStore(private val file: File) : KeyValueStore {
    private val values = Properties().apply {
        if (file.isFile) file.inputStream().use(::load)
    }

    override fun contains(key: String) = read(key) != null

    override fun getBoolean(key: String, default: Boolean) =
        read(key)?.toBooleanStrictOrNull() ?: default

    override fun getInt(key: String, default: Int) = read(key)?.toIntOrNull() ?: default

    override fun getFloat(key: String, default: Float) = read(key)?.toFloatOrNull() ?: default

    override fun getString(key: String): String? = read(key)

    override fun getStringSet(key: String): Set<String>? =
        read(key)?.let { if (it.isEmpty()) emptySet() else it.split(SEPARATOR).toSet() }

    override fun allStrings(): Map<String, String> =
        synchronized(values) { values.stringPropertyNames().associateWith { values.getProperty(it) } }

    override fun keys(): Set<String> = synchronized(values) { values.stringPropertyNames().toSet() }

    override fun edit(changes: KeyValueStore.Editor.() -> Unit) {
        synchronized(values) {
            object : KeyValueStore.Editor {
                override fun putBoolean(key: String, value: Boolean) { values.setProperty(key, value.toString()) }
                override fun putInt(key: String, value: Int) { values.setProperty(key, value.toString()) }
                override fun putFloat(key: String, value: Float) { values.setProperty(key, value.toString()) }
                override fun putString(key: String, value: String) { values.setProperty(key, value) }
                override fun putStringSet(key: String, value: Set<String>) {
                    values.setProperty(key, value.joinToString(SEPARATOR))
                }
                override fun remove(key: String) { values.remove(key) }
            }.changes()
            save()
        }
    }

    private fun read(key: String): String? = synchronized(values) { values.getProperty(key) }

    private fun save() {
        file.parentFile?.mkdirs()
        val partial = File(file.path + ".partial")
        partial.outputStream().use { values.store(it, null) }
        Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val SEPARATOR = "\u001F"
    }
}
