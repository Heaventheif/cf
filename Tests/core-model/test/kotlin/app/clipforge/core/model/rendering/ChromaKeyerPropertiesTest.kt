package app.clipforge.core.model.rendering

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keyer v2 over extreme settings and key colours: finite matte in 0..1, the key colour itself keys.
 */
class ChromaKeyerPropertiesTest {

    private val keys =
        listOf(
            ChromaKey.Settings(), // green
            ChromaKey.Settings(keyR = 0f, keyG = 0f, keyB = 1f), // blue
            ChromaKey.Settings(keyR = 0f, keyG = 0f, keyB = 0f), // black (luma key)
            ChromaKey.Settings(keyR = 1f, keyG = 1f, keyB = 1f), // white (luma key)
            ChromaKey.Settings(keyR = 0.5f, keyG = 0.5f, keyB = 0.5f),
        )
    private val settingsGrid =
        listOf(0.0, 0.5, 1.0).flatMap { a ->
            listOf(0.0, 0.5, 1.0).map { b ->
                ChromaKey.Settings(
                    tolerance = a,
                    softness = b,
                    edgeShift = if (b == 0.0) -1.0 else 1.0,
                    strength = if (a == 0.0) 0.25 else 8.0,
                )
            }
        }

    @Test
    fun `matte is finite and within the unit range for every setting and pixel`() {
        val pixels =
            (0..8).flatMap { r ->
                (0..8).flatMap { g -> (0..8).map { b -> Triple(r / 8f, g / 8f, b / 8f) } }
            }
        for (base in keys) for (s in settingsGrid) {
            val settings = s.copy(keyR = base.keyR, keyG = base.keyG, keyB = base.keyB)
            for ((r, g, b) in pixels) {
                val a = ChromaKeyer.alphaFor(r, g, b, settings)
                assertTrue("$settings ($r,$g,$b) -> $a", a.isFinite() && a in 0.0..1.0)
                val key = ChromaKeyer.keyOf(settings)
                val colour = ChromaKeyer.refineColour(key, r, g, b, a, settings)
                assertTrue(
                    "$settings ($r,$g,$b) -> $colour",
                    colour.toList().all { it.isFinite() && it in 0f..1f },
                )
            }
        }
    }

    @Test
    fun `the key colour is background and a far colour is foreground`() {
        for (base in keys) {
            val a = ChromaKeyer.alphaFor(base.keyR, base.keyG, base.keyB, base)
            assertTrue("$base keyed itself at $a", a < 0.05)
        }
        // A saturated red never keys against green, blue, black or white.
        for (base in keys.take(4)) {
            assertTrue("$base keyed red", ChromaKeyer.alphaFor(1f, 0f, 0f, base) > 0.9)
        }
    }

    @Test
    fun `clip black above clip white still yields a finite matte`() {
        val reversed = ChromaKey.Settings(clipBlack = 0.8, clipWhite = 0.2)
        for (i in 0..10) assertTrue(ChromaKeyer.alphaFor(i / 10f, 0f, 0f, reversed).isFinite())
        // Defaults are ordered.
        val d = ChromaKey.Settings()
        assertTrue(d.clipBlack <= d.clipWhite)
    }
}
