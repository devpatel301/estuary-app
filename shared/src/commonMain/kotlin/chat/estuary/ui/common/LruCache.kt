package chat.estuary.ui.common

/**
 * A small least-recently-used cache. Not thread-safe: for state used from the main thread
 * (composition and its coroutines).
 */
class LruCache<K : Any, V : Any>(private val maxSize: Int) {
    private val map = LinkedHashMap<K, V>()

    operator fun get(key: K): V? = map.remove(key)?.also { map[key] = it }

    fun put(key: K, value: V) {
        map.remove(key)
        map[key] = value
        while (map.size > maxSize) map.remove(map.keys.first())
    }

    fun remove(key: K): V? = map.remove(key)

    fun evictAll() = map.clear()
}
