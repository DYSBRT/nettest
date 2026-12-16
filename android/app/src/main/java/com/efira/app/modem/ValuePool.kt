package com.efira.app.modem

/**
 * Hands out one instance per distinct value (boxed numbers, lists, maps), so records kept for a whole session point at
 * shared values instead of a box each. An 8-hour log's chart samples held a million boxed numbers with at most five
 * thousand distinct values per field, and 82 thousand held-figure maps of which 12 thousand were distinct.
 *
 * Pooled values must never change. Holds at most [most] values, then starts over (values handed out stay shared), so a
 * live session's pool stays small. One thread at a time.
 */
internal class ValuePool(private val most: Int = 1 shl 17) {
    private var seen = HashMap<Any, Any>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> of(value: T?): T? {
        if (value == null) return null
        seen[value]?.let { return it as T }
        if (seen.size >= most) seen = HashMap()
        seen[value] = value
        return value
    }

    val size: Int get() = seen.size

    /** Drops the table (HashMap.clear keeps its array); for when nothing more is added. */
    fun release() {
        seen = HashMap()
    }
}

/**
 * An immutable map in two arrays, searched in order: for the few entries of a held carrier, about a tenth of a
 * LinkedHashMap's size. Equal to any map with the same entries; the hash is computed once.
 */
internal class ArrayMap<K, V>(private val keyArray: Array<Any?>, private val valueArray: Array<Any?>) : AbstractMap<K, V>() {
    private var hash = 0

    override val size: Int get() = keyArray.size

    override fun isEmpty() = keyArray.isEmpty()

    private fun indexOf(key: Any?): Int {
        for (i in keyArray.indices) if (keyArray[i] == key) return i
        return -1
    }

    override fun containsKey(key: K) = indexOf(key) >= 0

    @Suppress("UNCHECKED_CAST")
    override fun get(key: K): V? = indexOf(key).let { if (it < 0) null else valueArray[it] as V }

    override val entries: Set<Map.Entry<K, V>>
        get() = object : AbstractSet<Map.Entry<K, V>>() {
            override val size: Int get() = keyArray.size

            override fun iterator() = object : Iterator<Map.Entry<K, V>> {
                var next = 0

                override fun hasNext() = next < keyArray.size

                @Suppress("UNCHECKED_CAST")
                override fun next(): Map.Entry<K, V> {
                    if (next >= keyArray.size) throw NoSuchElementException()
                    val i = next++
                    return java.util.AbstractMap.SimpleImmutableEntry(keyArray[i] as K, valueArray[i] as V)
                }
            }
        }

    override fun hashCode(): Int {
        if (hash == 0) hash = super.hashCode()
        return hash
    }

    companion object {
        /** [map] as an ArrayMap, keys and values taken through [pool]. */
        fun <K, V> of(map: Map<K, V>, pool: ValuePool, value: (V) -> Any? = { it }): ArrayMap<K, V> {
            val keys = arrayOfNulls<Any?>(map.size)
            val values = arrayOfNulls<Any?>(map.size)
            var i = 0
            for ((k, v) in map) {
                keys[i] = pool.of(k as Any?)
                values[i] = value(v)?.let { pool.of(it) }
                i++
            }
            return ArrayMap(keys, values)
        }
    }
}
