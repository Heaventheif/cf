package app.clipforge.core.model.rendering

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The professional chroma keyer (luma/chroma opponent plane): shaded backdrop keys, neutrals and
 * skin stay opaque, every key color works, the edge controls behave. The GLSL twin in
 * ShaderSources mirrors these formulas.
 */
class ChromaKeyMathTest {

    private val green = ChromaKey.Settings()

    private fun keyed(r: Float, g: Float, b: Float, s: ChromaKey.Settings = green) =
        ChromaKey.alphaFor(r, g, b, s) < 0.02

    private fun kept(r: Float, g: Float, b: Float, s: ChromaKey.Settings = green) =
        ChromaKey.alphaFor(r, g, b, s) > 0.98

    @Test
    fun `green backdrop keys at every brightness level`() {
        assertTrue(keyed(0.10f, 0.90f, 0.10f))   // lit
        assertTrue(keyed(0.05f, 0.45f, 0.05f))   // shaded
        assertTrue(keyed(0.02f, 0.18f, 0.02f))   // deep shadow of the same cloth
    }

    @Test
    fun `subject colors stay opaque`() {
        assertTrue(kept(0.75f, 0.62f, 0.35f))    // blond hair
        assertTrue(kept(0.50f, 0.50f, 0.50f))    // gray shirt (neutral)
        assertTrue(kept(0.90f, 0.95f, 0.90f))    // white shirt carrying spill
        assertTrue(kept(0.85f, 0.60f, 0.50f))    // skin
        assertTrue(kept(0.90f, 0.10f, 0.10f))    // red
    }

    @Test
    fun `blue black and white keys work`() {
        val blue = ChromaKey.Settings(keyR = 0f, keyG = 0f, keyB = 1f)
        assertTrue(keyed(0.10f, 0.10f, 0.90f, blue))
        assertTrue(kept(0.10f, 0.90f, 0.10f, blue))
        val white = ChromaKey.Settings(keyR = 1f, keyG = 1f, keyB = 1f)
        assertTrue(keyed(0.95f, 0.95f, 0.95f, white))
        assertTrue(kept(0.10f, 0.10f, 0.10f, white))
        assertTrue(kept(0.10f, 0.90f, 0.10f, white))
        val black = ChromaKey.Settings(keyR = 0f, keyG = 0f, keyB = 0f)
        assertTrue(keyed(0.02f, 0.02f, 0.02f, black))
        assertTrue(kept(0.90f, 0.90f, 0.90f, black))
    }

    @Test
    fun `distance grows with brightness-corrected hue difference`() {
        val lit = ChromaKey.colorDistance(0.10f, 0.90f, 0.10f, green)
        val shaded = ChromaKey.colorDistance(0.05f, 0.45f, 0.05f, green)
        assertTrue("shaded backdrop $shaded must stay as close to the key as lit $lit",
            shaded <= lit + 0.05)
        assertTrue(ChromaKey.colorDistance(0.85f, 0.60f, 0.50f, green) > lit + 0.5)
    }

    @Test
    fun `softness zero gives a hard edge`() {
        val hard = ChromaKey.Settings(softness = 0.0)
        for (g in 0..100) {
            val a = ChromaKey.alphaFor(0.2f, g / 100f, 0.2f, hard)
            assertTrue("alpha $a at g=${g / 100f}", a == 0.0 || a == 1.0)
        }
    }

    @Test
    fun `edge shift chokes and expands the matte`() {
        // A yellow-green edge pixel sits inside the 0.35..0.95 feather band.
        val mid = ChromaKey.Settings(softness = 0.6)
        val a = ChromaKey.alphaFor(0.55f, 0.70f, 0.35f, mid)
        assertTrue("fixture must sit in the feather zone, got $a", a in 0.05..0.95)
        assertTrue(ChromaKey.alphaFor(0.55f, 0.70f, 0.35f, mid.copy(edgeShift = 0.3)) < a)
        assertTrue(ChromaKey.alphaFor(0.55f, 0.70f, 0.35f, mid.copy(edgeShift = -0.3)) > a)
    }

    @Test
    fun `tolerance is monotone`() {
        var previous = 1.0
        for (step in 0..10) {
            val a = ChromaKey.alphaFor(0.35f, 0.70f, 0.25f, green.copy(tolerance = step / 10.0))
            assertTrue("tolerance ${step / 10.0}: $a > $previous", a <= previous + 1e-9)
            previous = a
        }
    }

    @Test
    fun `spill suppression follows the key color`() {
        val (_, g, _) = ChromaKey.suppressSpill(0.4f, 0.8f, 0.4f, 1.0)
        assertEquals(0.4f, g, 0.001f)
        val (_, _, b) = ChromaKey.suppressSpill(0.4f, 0.4f, 0.8f, 1.0, 0f, 0f, 1f)
        assertEquals(0.4f, b, 0.001f)
        val (r, _, _) = ChromaKey.suppressSpill(0.8f, 0.4f, 0.4f, 1.0, 1f, 0f, 0f)
        assertEquals(0.4f, r, 0.001f)
        // No strength, or a key without a dominant channel: untouched.
        assertEquals(0.8f, ChromaKey.suppressSpill(0.4f, 0.8f, 0.4f, 0.0).second, 1e-6f)
        assertEquals(0.8f, ChromaKey.suppressSpill(0.4f, 0.8f, 0.4f, 1.0, 0.5f, 0.5f, 0.5f).second, 1e-6f)
    }

    @Test
    fun `decode reads every field and defaults the missing ones`() {
        val full = Json.parseToJsonElement(
            """{"keyR":0.1,"keyG":0.2,"keyB":0.9,"tolerance":0.4,"softness":0.2,
               "spillSuppression":0.7,"edgeShift":-0.25,"edgeFeather":0.5}""",
        )
        val s = ChromaKey.decode(full)!!
        assertEquals(0.1f, s.keyR, 1e-6f)
        assertEquals(0.9f, s.keyB, 1e-6f)
        assertEquals(0.4, s.tolerance, 1e-9)
        assertEquals(0.7, s.spillSuppression, 1e-9)
        assertEquals(-0.25, s.edgeShift, 1e-9)
        assertEquals(0.5, s.edgeFeather, 1e-9)

        // A project saved before the edge controls existed.
        val legacy = ChromaKey.decode(Json.parseToJsonElement("""{"keyR":0,"keyG":1,"keyB":0}"""))!!
        assertEquals(0.35, legacy.tolerance, 1e-9)
        assertEquals(0.0, legacy.edgeShift, 1e-9)
        assertEquals(0.0, legacy.edgeFeather, 1e-9)

        assertNull(ChromaKey.decode(null))
        assertNull(ChromaKey.decode(JsonPrimitive("green")))
        assertNull(ChromaKey.decode(Json.parseToJsonElement("""[1,2]""")))
    }
}
