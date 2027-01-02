package app.clipforge.core.model.rendering

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background-removal settings, matte math and persistence extras. */
class BackgroundRemovalTest {

    @Test
    fun `alpha is a smooth step around the threshold`() {
        val s = BackgroundRemoval.Settings()
        assertEquals(0.0, BackgroundRemoval.alphaFor(0.0, s), 1e-9)
        assertEquals(1.0, BackgroundRemoval.alphaFor(1.0, s), 1e-9)
        assertEquals(0.5, BackgroundRemoval.alphaFor(0.5, s), 1e-9)
        var previous = -1.0
        for (step in 0..20) {
            val a = BackgroundRemoval.alphaFor(step / 20.0, s)
            assertTrue(a >= previous)
            previous = a
        }
    }

    @Test
    fun `edge shift moves the cut and invert flips it`() {
        val s = BackgroundRemoval.Settings(threshold = 0.5, edgeFeather = 0.2)
        val base = BackgroundRemoval.alphaFor(0.5, s)
        assertTrue(BackgroundRemoval.alphaFor(0.5, s.copy(edgeShift = 0.4)) < base)
        assertTrue(BackgroundRemoval.alphaFor(0.5, s.copy(edgeShift = -0.4)) > base)
        val inverted = BackgroundRemoval.alphaFor(0.2, s.copy(invert = true))
        assertEquals(1.0 - BackgroundRemoval.alphaFor(0.2, s), inverted, 1e-9)
    }

    @Test
    fun `replacement modes resolve to a uniform index`() {
        val s = BackgroundRemoval.Settings()
        assertEquals(0, BackgroundRemoval.replacementIndex(s))
        assertEquals(1, BackgroundRemoval.replacementIndex(s.copy(replacement = "color")))
        assertEquals(2, BackgroundRemoval.replacementIndex(s.copy(replacement = "blur")))
        assertEquals(0, BackgroundRemoval.replacementIndex(s.copy(replacement = "unknown")))
    }

    @Test
    fun `matte size keeps the aspect on the longest side of the chosen resolution`() {
        assertEquals(768 to 432, BackgroundRemoval.Matte.sizeFor(1920, 1080))
        assertEquals(432 to 768, BackgroundRemoval.Matte.sizeFor(1080, 1920))
        assertEquals(768 to 384, BackgroundRemoval.Matte.sizeFor(100, 50))
        assertEquals(1 to 1, BackgroundRemoval.Matte.sizeFor(0, 0))
        assertEquals(768 to 1, BackgroundRemoval.Matte.sizeFor(4000, 8))
        assertEquals(512 to 288, BackgroundRemoval.Matte.sizeFor(1920, 1080, BackgroundRemoval.Matte.MIN_SIDE))
        assertEquals(1024 to 576, BackgroundRemoval.Matte.sizeFor(1920, 1080, 1024))
    }

    @Test
    fun `resolution names map to the longest input side`() {
        assertEquals(512, BackgroundRemoval.matteMaxSide(BackgroundRemoval.MATTE_LOW))
        assertEquals(768, BackgroundRemoval.matteMaxSide(BackgroundRemoval.MATTE_BALANCED))
        assertEquals(1024, BackgroundRemoval.matteMaxSide(BackgroundRemoval.MATTE_HIGH))
        assertEquals(768, BackgroundRemoval.matteMaxSide("unknown"))
    }

    @Test
    fun `model input is never below 512 on a side - wide and tall sources are letterboxed`() {
        // 16:9 at 768: 768 x 432 content is padded to 768 x 512 (40 rows above and below).
        val wide = BackgroundRemoval.Matte.inputSizeFor(1920, 1080)
        assertEquals(768, wide.contentW)
        assertEquals(432, wide.contentH)
        assertEquals(768, wide.inputW)
        assertEquals(512, wide.inputH)
        assertEquals(40, wide.padY)
        assertEquals(0, wide.padX)
        // Portrait: the columns are padded instead.
        val tall = BackgroundRemoval.Matte.inputSizeFor(1080, 1920)
        assertEquals(432, tall.contentW)
        assertEquals(768, tall.contentH)
        assertEquals(512, tall.inputW)
        assertEquals(768, tall.inputH)
        assertEquals(40, tall.padX)
        assertEquals(0, tall.padY)
        // An extreme banner keeps one content row, padded to the minimum on the other axis.
        val banner = BackgroundRemoval.Matte.inputSizeFor(4000, 8)
        assertEquals(768 to 1, banner.contentW to banner.contentH)
        assertEquals(768 to 512, banner.inputW to banner.inputH)
        // Square: no padding at all.
        val square = BackgroundRemoval.Matte.inputSizeFor(1000, 1000)
        assertEquals(0, square.padX)
        assertEquals(0, square.padY)
        assertTrue(square.inputW >= BackgroundRemoval.Matte.MIN_SIDE && square.inputH >= BackgroundRemoval.Matte.MIN_SIDE)
        // Degenerate sources still produce a valid input.
        val empty = BackgroundRemoval.Matte.inputSizeFor(0, 0)
        assertEquals(512 to 512, empty.inputW to empty.inputH)
    }

    @Test
    fun `cropping a letterboxed matte keeps only the picture rows and columns`() {
        val size = BackgroundRemoval.Matte.InputSize(contentW = 2, contentH = 2, inputW = 4, inputH = 4)
        // Row-major, top-down; the padding holds 9, the content 1..4.
        val mask = floatArrayOf(9f, 9f, 9f, 9f, 9f, 1f, 2f, 9f, 9f, 3f, 4f, 9f, 9f, 9f, 9f, 9f)
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), BackgroundRemoval.Matte.cropContent(mask, size), 0f)
        // A matte of another size is not this input's: returned untouched for the caller to reject.
        val other = floatArrayOf(1f, 2f, 3f)
        assertSame(other, BackgroundRemoval.Matte.cropContent(other, size))
    }

    @Test
    fun `temporal smoothing blends toward the previous matte`() {
        val previous = floatArrayOf(0f, 0f, 0f, 0f)
        val next = floatArrayOf(1f, 1f, 1f, 1f)
        assertArrayEquals(next, BackgroundRemoval.Matte.smooth(previous, next, 0.0), 0f)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f), BackgroundRemoval.Matte.smooth(previous, next, 0.5), 1e-6f)
        // Never fully frozen: at most 90% of the previous frame is kept.
        assertTrue(BackgroundRemoval.Matte.smooth(previous, next, 1.0)[0] > 0.09f)
        // First frame or a source-size change: the new matte is used as is.
        assertArrayEquals(next, BackgroundRemoval.Matte.smooth(null, next, 0.5), 0f)
        assertArrayEquals(next, BackgroundRemoval.Matte.smooth(floatArrayOf(0f), next, 0.5), 0f)
    }

    @Test
    fun `matte bytes pack to 8 bits`() {
        val bytes = BackgroundRemoval.Matte.toBytes(floatArrayOf(0f, 0.5f, 1f, 1.2f, -0.5f))
        assertEquals(listOf<Byte>(0, -128, -1, -1, 0), bytes.toList())
    }

    @Test
    fun `bilinear sampling hits corners edges and center`() {
        val mask = floatArrayOf(0f, 1f, 0f, 1f)   // 2 x 2, left column 0, right column 1
        assertEquals(0f, BackgroundRemoval.Matte.bilinear(mask, 2, 2, 0f, 0f), 1e-6f)
        assertEquals(1f, BackgroundRemoval.Matte.bilinear(mask, 2, 2, 1f, 1f), 1e-6f)
        assertEquals(0.5f, BackgroundRemoval.Matte.bilinear(mask, 2, 2, 0.5f, 0.5f), 1e-6f)
        assertEquals(0.5f, BackgroundRemoval.Matte.bilinear(mask, 2, 2, 0.5f, 0f), 1e-6f)
        assertEquals(0f, BackgroundRemoval.Matte.bilinear(FloatArray(0), 0, 0, 0.5f, 0.5f), 0f)
    }

    @Test
    fun `decode reads every field defaults the missing ones and rejects malformed input`() {
        val full = BackgroundRemoval.decode(
            Json.parseToJsonElement(
                """{"threshold":0.6,"edgeFeather":0.1,"edgeShift":0.2,"smoothing":0.25,"invert":true,
                   "replacement":"color","replacementColor":4278190335,"backgroundBlur":0.8}""",
            ),
        )!!
        assertEquals(0.6, full.threshold, 1e-9)
        assertEquals(0.2, full.edgeShift, 1e-9)
        assertEquals(0.25, full.smoothing, 1e-9)
        assertTrue(full.invert)
        assertEquals(BackgroundRemoval.REPLACE_COLOR, full.replacement)
        assertEquals(0xFF0000FF, full.replacementColor)
        assertEquals(0.8, full.backgroundBlur, 1e-9)

        val empty = BackgroundRemoval.decode(Json.parseToJsonElement("{}"))!!
        assertEquals(BackgroundRemoval.Settings(), empty)
        assertEquals(BackgroundRemoval.DEFAULT_REPLACEMENT_COLOR, empty.replacementColor)

        val unknownMode = BackgroundRemoval.decode(
            Json.parseToJsonElement("""{"replacement":"sparkles","invert":"1.0"}"""),
        )!!
        assertEquals(BackgroundRemoval.REPLACE_TRANSPARENT, unknownMode.replacement)
        assertTrue(unknownMode.invert)

        assertNull(BackgroundRemoval.decode(null))
        assertNull(BackgroundRemoval.decode(JsonPrimitive("x")))
        assertNull(BackgroundRemoval.decode(Json.parseToJsonElement("""[1]""")))
    }
}
