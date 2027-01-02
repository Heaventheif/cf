package app.clipforge.core.model.rendering

/**
 * Phase 2.1 cache-key fix: a 64-bit STRUCTURAL version stamp. The renderers used 32-bit
 * `hashCode()` values as texture/bitmap cache versions and keys — a 32-bit collision silently
 * served a STALE texture (the wrong image or an outdated text style). This mixes the parts'
 * stable representations into a 64-bit FNV-style digest with a final avalanche step, reducing
 * the practical collision space from 2^32 to 2^64.
 *
 * Pure math, no allocations beyond the vararg box; runs on the GL thread per layer.
 */
object ContentVersion {

    fun of(vararg parts: Any?): Long {
        var h = -0x61c8864680b583ebL   // odd 64-bit seed (golden-ratio derived)
        for (p in parts) h = mix(h, p)
        return avalanche(h)
    }

    // FNV prime; every absorbed 64-bit word is xored in and the state multiplied.
    private const val PRIME = 0x100000001B3L

    private fun absorb(h: Long, v: Long): Long = (h xor v) * PRIME

    /**
     * Absorbs a type tag before every scalar value: without it `Int 1`, `Long 1`, `Float
     * 1.4012985e-45f` (raw bits 1) and `null`-like zero words produced the SAME digest, so a
     * list whose element type changed between versions could keep a stale cache entry.
     */
    private fun tagged(h: Long, tag: Long, v: Long): Long = absorb(absorb(h, tag), v)

    private fun mix(h: Long, v: Any?): Long = when (v) {
        null -> absorb(h, 0x16L)
        is String -> {
            var x = absorb(h, 0x17L)
            for (c in v) x = absorb(x, c.code.toLong())
            x
        }
        is Boolean -> tagged(h, 0x15L, if (v) 1L else 0L)
        is Int -> tagged(h, 0x11L, v.toLong())
        is Long -> tagged(h, 0x12L, v)
        is Float -> tagged(h, 0x13L, v.toRawBits().toLong())
        is Double -> tagged(h, 0x14L, v.toRawBits())
        is Enum<*> -> tagged(h, 0x18L, v.name.hashCode().toLong())
        is List<*> -> {
            var x = tagged(h, 0x19L, v.size.toLong())
            for (e in v) x = mix(x, e)
            x
        }
        is Map<*, *> -> {
            var x = tagged(h, 0x1AL, v.size.toLong())
            for ((k, value) in v) {
                x = mix(x, k)
                x = mix(x, value)
            }
            x
        }
        else -> tagged(h, 0x1BL, v.hashCode().toLong())   // nested data classes
    }

    /** SplitMix64 finalizer — full avalanche of all 64 bits. */
    private fun avalanche(x0: Long): Long {
        var z = x0
        // 0x9E3779B97F4A7C15 (the golden-ratio constant) as a SIGNED literal:
        // the unsigned form exceeds Long.MAX_VALUE and does not compile.
        z += -0x61C8864680B583EBL
        z = (z xor (z ushr 30)) * -0x40A7B892E31B1A47L
        z = (z xor (z ushr 27)) * -0x6AE6D72D9D1C6B2FL
        return z xor (z ushr 31)
    }
}
