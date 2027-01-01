package app.clipforge.data.repository

/**
 * P3.13: a bounded identity-keyed cache for the undo-chain serialization. Keys are compared
 * by IDENTITY (IdentityHashMap — no equals/hashCode cost, no equal-value stale hits).
 * NOTE: the references are STRONG, not weak — the cache DOES keep a state alive until it
 * is evicted by capacity (insertion-order oldest-first drop). The undo chain holds its
 * states strongly anyway (the session's stacks), so this adds no NEW lifetime; a state the
 * session evicted stays cached only until the next capacity eviction drops it.
 * Not thread-safe by itself — persistUndoHistory runs inside the project's persist mutex.
 */
internal class IdentityBoundedCache<K : Any, V>(private val capacity: Int) {
    init { require(capacity > 0) }

    private val map = java.util.IdentityHashMap<K, V>()
    /** Insertion order: IdentityHashMap has none of its own. */
    private val order = ArrayDeque<K>()

    /** The cached value for [key], computing and caching [default] on a miss. */
    fun getOrPut(key: K, default: () -> V): V {
        map[key]?.let { return it }
        val v = default()
        if (map.size >= capacity) map.remove(order.removeFirst())
        order.addLast(key)
        map[key] = v
        return v
    }

    /** Current entry count (tests). */
    val size: Int get() = map.size

    /** Drops every entry (the owning project's state was deleted / reset). */
    fun clear() {
        map.clear()
        order.clear()
    }
}
