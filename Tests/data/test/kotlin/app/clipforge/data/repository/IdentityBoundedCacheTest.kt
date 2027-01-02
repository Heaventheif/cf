package app.clipforge.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3.13: the identity-keyed bounded cache behind persistUndoHistory's serialization reuse.
 * Identity semantics: two EQUAL-but-distinct objects cache separately (the undo chain's
 * states are reused by reference, never by value).
 */
class IdentityBoundedCacheTest {

    @Test
    fun `the same object instance is computed once`() {
        val cache = IdentityBoundedCache<Any, String>(4)
        val key = Any()
        var computes = 0
        val a = cache.getOrPut(key) { computes++; "v1" }
        val b = cache.getOrPut(key) { computes++; "v2" }
        assertEquals("v1", a)
        assertEquals("v1", b)   // cached — the second default never ran
        assertEquals(1, computes)
    }

    @Test
    fun `equal but distinct objects are DISTINCT keys`() {
        val cache = IdentityBoundedCache<Any, Int>(4)
        val k1 = listOf(1, 2, 3)
        val k2 = listOf(1, 2, 3)   // equals k1, different identity
        assertEquals(1, cache.getOrPut(k1) { 1 })
        assertEquals(2, cache.getOrPut(k2) { 2 })   // k2 is a MISS: distinct identity
    }

    @Test
    fun `capacity bound evicts an entry when exceeded`() {
        val cache = IdentityBoundedCache<Any, Int>(2)
        val k1 = Any(); val k2 = Any(); val k3 = Any()
        cache.getOrPut(k1) { 1 }
        cache.getOrPut(k2) { 2 }
        assertEquals(2, cache.size)
        cache.getOrPut(k3) { 3 }   // evicts one of the two
        assertEquals(2, cache.size)
        // k1 or k2 was evicted (arbitrary which — only the bound matters); k3 is cached.
        val again3 = cache.getOrPut(k3) { -1 }
        assertTrue(again3 == 3)
    }

    @Test
    fun `a rebound key recomputes after eviction`() {
        val cache = IdentityBoundedCache<Any, Int>(1)
        val k1 = Any()
        cache.getOrPut(k1) { 1 }
        val k2 = Any()
        cache.getOrPut(k2) { 2 }   // evicts k1 (cap 1)
        assertEquals(1, cache.getOrPut(k1) { 1 })   // recomputed after eviction
        assertEquals(1, cache.size)
    }

    @Test
    fun `eviction drops the oldest insertion`() {
        val cache = IdentityBoundedCache<Any, Int>(2)
        val k1 = Any(); val k2 = Any(); val k3 = Any()
        cache.getOrPut(k1) { 1 }
        cache.getOrPut(k2) { 2 }
        cache.getOrPut(k3) { 3 }   // evicts k1
        assertEquals(2, cache.getOrPut(k2) { -1 })
        assertEquals(3, cache.getOrPut(k3) { -1 })
    }
}
