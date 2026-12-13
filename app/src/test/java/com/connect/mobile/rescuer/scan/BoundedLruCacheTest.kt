package com.connect.mobile.rescuer.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OSP-89: [BoundedLruCache] sınır, erişim yenileme ve tahliye testleri.
 */
class BoundedLruCacheTest {

    @Test(expected = IllegalArgumentException::class)
    fun nonPositiveCapacityThrows() {
        BoundedLruCache<String, Int>(0)
    }

    @Test
    fun evictsOldestUnusedEntryWhenCapacityExceeded() {
        val cache = BoundedLruCache<String, Int>(3)
        cache.put("a", 1)
        cache.put("b", 2)
        cache.put("c", 3)

        // "a" okununca en son erişilen olur; artık en eski "b"dir.
        assertEquals(1, cache.get("a"))

        cache.put("d", 4)

        assertEquals(3, cache.size)
        assertTrue(cache.containsKey("a"))
        assertFalse(cache.containsKey("b"))
        assertNull(cache.get("b"))
        assertTrue(cache.containsKey("c"))
        assertTrue(cache.containsKey("d"))
    }

    @Test
    fun updatingExistingKeyDoesNotIncreaseSizeAndClearEmptiesCache() {
        val cache = BoundedLruCache<Int, String>(2)
        cache.put(1, "bir")
        cache.put(2, "iki")
        cache.put(1, "bir-guncel")

        assertEquals(2, cache.size)
        assertEquals("bir-guncel", cache.get(1))

        cache.clear()
        assertEquals(0, cache.size)
        assertNull(cache.get(1))
    }
}
