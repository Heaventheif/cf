package app.clipforge.feature.editor

/**
 * Lazy-list keys for [items]: the item id, made unique by a suffix when the id repeats. A
 * hand-edited or imported project can carry two sources or cues with one id, and a repeated
 * LazyColumn key throws `IllegalArgumentException` on composition.
 */
internal fun <T> List<T>.lazyKeys(id: (T) -> String): List<String> {
    val seen = HashMap<String, Int>()
    return map { item ->
        val base = id(item)
        val nth = seen[base] ?: 0
        seen[base] = nth + 1
        if (nth == 0) base else "$base#$nth"
    }
}
