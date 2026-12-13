package com.connect.mobile.rescuer.scan

/**
 * OSP-89: Android bağımlılığı olmayan, sabit kapasiteli LRU önbelleği.
 *
 * [LinkedHashMap] erişim sırasıyla (`accessOrder = true`) tutulur; kapasite aşıldığında
 * en uzun süredir erişilmeyen kayıt çıkarılır. Eşzamanlı erişim çağıran tarafından
 * (örneğin [ScanPacketProcessor] içindeki Mutex ile) korunur.
 */
class BoundedLruCache<K : Any, V : Any>(val capacity: Int) {
    init {
        require(capacity > 0) { "capacity 0'dan büyük olmalı: $capacity" }
    }

    private val map = object : LinkedHashMap<K, V>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > capacity
    }

    val size: Int
        get() = map.size

    fun get(key: K): V? = map[key]

    fun put(key: K, value: V): V? = map.put(key, value)

    fun containsKey(key: K): Boolean = map.containsKey(key)

    fun clear() {
        map.clear()
    }
}
