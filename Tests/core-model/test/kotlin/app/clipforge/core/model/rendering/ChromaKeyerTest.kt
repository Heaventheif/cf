package app.clipforge.core.model.rendering

import kotlin.math.abs
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Chroma keyer v2 on the acceptance colours of the review: the four screen shades key out once
 * the screen colour was sampled (the eyedropper) and Shadow / Strength were adjusted, while
 * skin, gray and white stay fully opaque.
 */
class ChromaKeyerTest {

    private val teal = intArrayOf(40, 160, 120)
    private val lime = intArrayOf(130, 180, 50)
    private val dark = intArrayOf(25, 60, 35)
    private val pale = intArrayOf(170, 215, 175)
    private val screens = listOf("teal" to teal, "lime" to lime, "dark" to dark, "pale" to pale)
    private val skin = intArrayOf(200, 150, 120)
    private val gray = intArrayOf(128, 128, 128)
    private val white = intArrayOf(255, 255, 255)
    private val black = intArrayOf(0, 0, 0)

    private fun key(rgb: IntArray, adjust: ChromaKey.Settings.() -> ChromaKey.Settings = { this }) =
        ChromaKey.Settings(keyR = rgb[0] / 255f, keyG = rgb[1] / 255f, keyB = rgb[2] / 255f).adjust()

    private fun alpha(rgb: IntArray, s: ChromaKey.Settings) =
        ChromaKeyer.alphaFor(rgb[0] / 255f, rgb[1] / 255f, rgb[2] / 255f, s)

    @Test
    fun `each sampled screen shade is removed by the key sampled from it`() {
        for ((name, rgb) in screens) {
            val a = alpha(rgb, key(rgb))
            assertTrue("$name screen keyed by itself must vanish (alpha $a)", a < 0.01)
        }
    }

    @Test
    fun `skin gray and white stay opaque under every sampled screen colour`() {
        for ((name, rgb) in screens) {
            val k = key(rgb)
            assertEquals("skin under $name key", 1.0, alpha(skin, k), 1e-6)
            assertEquals("gray under $name key", 1.0, alpha(gray, k), 1e-6)
            assertEquals("white under $name key", 1.0, alpha(white, k), 1e-6)
            assertEquals("black under $name key", 1.0, alpha(black, k), 1e-6)
        }
    }

    @Test
    fun `one screen colour with adjusted shadow and strength keys its shadows and tilted shades`() {
        val green = key(intArrayOf(0, 177, 64))
        // Defaults: the dark shadow of the screen is mostly keyed by the shadow tolerance alone.
        assertTrue("dark shadow at defaults (alpha ${alpha(dark, green)})", alpha(dark, green) < 0.35)
        val adjusted = green.copy(strength = 3.0, shadow = 1.0)
        assertTrue("dark shadow (alpha ${alpha(dark, adjusted)})", alpha(dark, adjusted) < 0.05)
        assertTrue("teal shade (alpha ${alpha(teal, adjusted)})", alpha(teal, adjusted) < 0.1)
        assertEquals("skin", 1.0, alpha(skin, adjusted), 1e-6)
        assertEquals("gray", 1.0, alpha(gray, adjusted), 1e-6)
        assertEquals("white", 1.0, alpha(white, adjusted), 1e-6)
        assertEquals("black", 1.0, alpha(black, adjusted), 1e-6)
        // The lime shade needs the full hue tolerance; it goes too, and neutral colors still hold.
        val wide = green.copy(strength = 8.0, shadow = 1.0)
        assertTrue("lime shade (alpha ${alpha(lime, wide)})", alpha(lime, wide) < 0.1)
        assertEquals("skin at wide strength", 1.0, alpha(skin, wide), 1e-6)
        assertEquals("gray at wide strength", 1.0, alpha(gray, wide), 1e-6)
        assertEquals("white at wide strength", 1.0, alpha(white, wide), 1e-6)
    }

    @Test
    fun `a pale washed screen needs its own sample - one saturated key keeps it`() {
        val green = key(intArrayOf(0, 177, 64))
        // (170,215,175) carries under a third of the key's chroma: no single tolerance removes it
        // without removing gray as well, so the eyedropper is applied on that area instead.
        assertTrue(alpha(pale, green) > 0.5)
        assertTrue(alpha(pale, key(pale)) < 0.01)
        assertEquals(1.0, alpha(gray, key(pale)), 1e-6)
    }

    @Test
    fun `colors outside the key's family never key however close their chroma looks`() {
        for (strength in listOf(1.0, 2.0, 4.0)) {
            val green = key(intArrayOf(0, 177, 64)).copy(strength = strength)
            assertEquals("blue", 1.0, alpha(intArrayOf(40, 60, 200), green), 1e-6)
            assertEquals("red", 1.0, alpha(intArrayOf(200, 40, 40), green), 1e-6)
            assertEquals("yellow", 1.0, alpha(intArrayOf(255, 255, 0), green), 1e-6)
        }
        // Cyan shares the key's leading channel only on par (g == b): it keys at wide strength only.
        val green = key(intArrayOf(0, 177, 64))
        assertEquals(1.0, alpha(intArrayOf(0, 255, 255), green), 1e-6)
        assertEquals(1.0, alpha(intArrayOf(40, 60, 200), green.copy(strength = 8.0)), 1e-6)
    }

    @Test
    fun `clip black and white set the ends of the soft ramp`() {
        val green = key(intArrayOf(0, 177, 64))
        val k = ChromaKeyer.keyOf(green)
        val mix = intArrayOf(100, 170, 100)
        val d = ChromaKeyer.distance(k, mix[0] / 255f, mix[1] / 255f, mix[2] / 255f, green)
        assertEquals(0.0, alpha(mix, green.copy(clipBlack = d + 0.01)), 1e-6)
        assertEquals(1.0, alpha(mix, green.copy(clipWhite = d - 0.01)), 1e-6)
    }

    @Test
    fun `black white and gray screens key on luma`() {
        val whiteKey = key(white)
        assertEquals(0.0, alpha(white, whiteKey), 1e-6)
        assertEquals(1.0, alpha(gray, whiteKey), 1e-6)
        assertEquals(1.0, alpha(black, whiteKey), 1e-6)
        assertEquals(1.0, alpha(skin, whiteKey), 1e-6)
        val blackKey = key(black)
        assertEquals(0.0, alpha(black, blackKey), 1e-6)
        assertEquals(1.0, alpha(white, blackKey), 1e-6)
        assertEquals(1.0, alpha(skin, blackKey), 1e-6)
    }

    @Test
    fun `despill keeps the luminance and leaves skin and neutrals alone`() {
        val green = key(intArrayOf(0, 177, 64))
        val k = ChromaKeyer.keyOf(green)
        fun luma(c: Triple<Float, Float, Float>) = 0.2126 * c.first + 0.7152 * c.second + 0.0722 * c.third
        // Hair with green spill on it, opaque.
        val spilled = Triple(90f / 255f, 120f / 255f, 80f / 255f)
        val cleaned = ChromaKeyer.refineColour(k, spilled.first, spilled.second, spilled.third, 1.0, green)
        assertTrue("the green excess goes", cleaned.second < spilled.second - 0.01f)
        assertEquals("luminance is preserved", luma(spilled), luma(cleaned), 1e-4)
        // Skin and neutrals have no green excess: untouched.
        assertEquals(skin[0] / 255f, ChromaKeyer.refineColour(k, skin[0] / 255f, skin[1] / 255f, skin[2] / 255f, 1.0, green).first, 1e-6f)
        val neutral = Triple(0.5f, 0.5f, 0.5f)
        assertEquals(neutral, ChromaKeyer.refineColour(k, 0.5f, 0.5f, 0.5f, 1.0, green))
        // An edge pixel is despilled harder than an opaque one.
        val edge = ChromaKeyer.refineColour(k, spilled.first, spilled.second, spilled.third, 0.2, green)
        assertTrue(edge.second < cleaned.second)
        // Despill off: only the decontamination runs.
        val off = ChromaKeyer.refineColour(k, spilled.first, spilled.second, spilled.third, 1.0, green.copy(despill = 0.0))
        assertEquals(spilled, off)
    }

    @Test
    fun `decontamination recovers the subject color of an edge pixel`() {
        val green = key(intArrayOf(0, 177, 64))
        val k = ChromaKeyer.keyOf(green)
        // Half skin, half screen.
        val mixed = Triple((skin[0] + 0) / 2f / 255f, (skin[1] + 177) / 2f / 255f, (skin[2] + 64) / 2f / 255f)
        val recovered = ChromaKeyer.refineColour(k, mixed.first, mixed.second, mixed.third, 0.5, green.copy(despill = 0.0))
        assertTrue(abs(recovered.first - skin[0] / 255f) < 0.03f)
        assertTrue(abs(recovered.second - skin[1] / 255f) < 0.03f)
        assertTrue(abs(recovered.third - skin[2] / 255f) < 0.03f)
    }

    @Test
    fun `projects saved before the keyer keep version 1 and new keys start at version 2`() {
        assertEquals(ChromaKey.KEYER_V2, ChromaKey.Settings().keyerVersion)
        val old = ChromaKey.decode(Json.parseToJsonElement("""{"keyR":0.1,"keyG":0.8,"keyB":0.2}"""))!!
        assertEquals(ChromaKey.KEYER_V1, old.keyerVersion)
        val current = ChromaKey.decode(Json.parseToJsonElement("""{"keyerVersion":2.0,"strength":4.0,"shadow":1.0,"clipWhite":0.9,"choke":-0.5,"despill":0.0}"""))!!
        assertEquals(ChromaKey.KEYER_V2, current.keyerVersion)
        assertEquals(4.0, current.strength, 0.0)
        assertEquals(1.0, current.shadow, 0.0)
        assertEquals(0.9, current.clipWhite, 0.0)
        assertEquals(-0.5, current.choke, 0.0)
        assertEquals(0.0, current.despill, 0.0)
        // Out-of-range and non-finite values are clamped or defaulted, never sent to a uniform.
        val clamped = ChromaKey.decode(Json.parseToJsonElement("""{"keyerVersion":7.0,"strength":99.0,"clipWhite":"x"}"""))!!
        assertEquals(ChromaKey.KEYER_V2, clamped.keyerVersion)
        assertEquals(8.0, clamped.strength, 0.0)
        assertEquals(0.35, clamped.clipWhite, 0.0)
    }
}
