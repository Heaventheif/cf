package app.clipforge.core.model.export

import app.clipforge.core.model.probe.VideoEncoderLimits
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Output sizing over random canvases: even, bounded, aspect-preserving, and accepted by its own
 * gate.
 */
class ExportSizingPropertiesTest {

    @Test
    fun `output size is even bounded and keeps the canvas aspect within rounding`() {
        for (seed in 1L..400L) {
            val rnd = Random(seed)
            val cw = (1..8000).random(rnd)
            val ch = (1..8000).random(rnd)
            val short = listOf(60, 480, 720, 1080, 1440, 2160, 4320).random(rnd)
            val settings = ExportSettings(shortSidePx = short)
            val (w, h) = settings.outputSize(cw, ch)
            assertTrue("seed $seed $w x $h", w >= 2 && h >= 2)
            assertTrue("seed $seed $w x $h", w % 2 == 0 && h % 2 == 0)
            assertEquals("seed $seed", null, settings.sizeProblem(cw, ch, maxSupported = null))
            val target = if (cw >= ch) short.toDouble() else short.toDouble()
            val produced = if (w >= h) h.toDouble() else w.toDouble()
            assertTrue(
                "seed $seed short side $produced vs $target",
                kotlin.math.abs(produced - target) <= 1.0,
            )
            val ratio = w.toDouble() / h
            val canvasRatio = cw.toDouble() / ch
            // Even rounding of a tiny output shifts the aspect by at most one pixel per side.
            assertTrue(
                "seed $seed aspect $ratio vs $canvasRatio",
                kotlin.math.abs(ratio - canvasRatio) / canvasRatio < 2.0 / short,
            )
            // A square canvas yields a square output.
            if (cw == ch) assertEquals(w, h)
        }
    }

    @Test
    fun `alignment keeps a legal size and never returns zero`() {
        for (seed in 1L..200L) {
            val rnd = Random(seed)
            val w = (1..4000).random(rnd)
            val h = (1..4000).random(rnd)
            val wa = listOf(1, 2, 4, 8, 16, 32, 64, 0, -3).random(rnd)
            val ha = listOf(1, 2, 4, 8, 16, 32, 64, 0, -3).random(rnd)
            val (aw, ah) = EncoderConfigPolicy.alignToCodec(w, h, wa, ha)
            assertTrue("seed $seed $aw", aw >= 1 && ah >= 1)
            assertTrue(
                "seed $seed $aw",
                aw <= EncoderConfigPolicy.MAX_DIMENSION && ah <= EncoderConfigPolicy.MAX_DIMENSION,
            )
            val effW = if (wa >= 1) wa else 1
            val effH = if (ha >= 1) ha else 1
            if (aw < EncoderConfigPolicy.MAX_DIMENSION) assertEquals("seed $seed", 0, aw % effW)
            if (ah < EncoderConfigPolicy.MAX_DIMENSION) assertEquals("seed $seed", 0, ah % effH)
            // With limits that reject the round-up, the policy finds an aligned pair or reports via
            // the gate.
            val limits = VideoEncoderLimits(maxWidth = aw, maxHeight = ah)
            val pair = EncoderConfigPolicy.alignWithinLimits(w, h, effW, effH, limits)
            assertTrue("seed $seed $pair", pair.first >= 1 && pair.second >= 1)
        }
    }

    @Test
    fun `bitrate and size estimates are finite and bounded`() {
        for (bpp in listOf(0.0, 0.01, 0.1, 1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val bitrate = EncoderConfigPolicy.safeBitrate(bpp, 1920, 1080, 30)
            assertTrue(
                "$bpp -> $bitrate",
                bitrate in
                    EncoderConfigPolicy.MIN_VIDEO_BITRATE..EncoderConfigPolicy.MAX_VIDEO_BITRATE,
            )
        }
        assertEquals(0L, EncoderConfigPolicy.estimatedSizeBytes(1_000_000, 0L, true))
        assertEquals(0L, EncoderConfigPolicy.estimatedSizeBytes(1_000_000, -5L, true))
        assertTrue(EncoderConfigPolicy.estimatedSizeBytes(1_000_000, Long.MAX_VALUE / 2, true) > 0)
        assertNull(EncoderConfigPolicy.selectLevel(1920, 1080, 30, emptyList()))
    }
}
