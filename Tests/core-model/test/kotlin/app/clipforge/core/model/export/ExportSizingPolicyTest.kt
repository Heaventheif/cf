package app.clipforge.core.model.export

import app.clipforge.core.model.probe.VideoEncoderLimits
import app.clipforge.core.model.rendering.CanvasFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Export sizing: the encoder's minimum size is part of the gate (BUG-13), the alignment can
 * round DOWN when rounding up would exceed the encoder (BUG-11), and the composition keeps
 * the canvas aspect inside an aligned output (BUG-11 letterbox).
 */
class ExportSizingPolicyTest {

    private val capped1080 = VideoEncoderLimits(maxWidth = 1920, maxHeight = 1080)

    @Test
    fun `limits accept sizes above the reported minimum and refuse smaller ones`() {
        val limits = VideoEncoderLimits(1920, 1080, minWidth = 128, minHeight = 128)
        assertTrue(limits.supportsSize(1920, 1080))
        assertTrue(limits.supportsSize(1080, 1920))
        assertTrue(limits.supportsSize(128, 128))
        assertFalse("120p is below the 128 minimum", limits.supportsSize(214, 120))
        assertTrue(limits.belowMinimum(214, 120))
        assertFalse(limits.belowMinimum(4000, 4000))
        assertEquals("128×128", limits.describeMinimum)
        assertEquals("1920×1080", limits.describe)
        assertNull(VideoEncoderLimits(1920, 1080).describeMinimum)
        assertTrue("no minimum reported: the gate stays open", VideoEncoderLimits(1920, 1080).supportsSize(214, 120))
    }

    @Test
    fun `an asymmetric minimum applies to either orientation`() {
        val limits = VideoEncoderLimits(4096, 2160, minWidth = 64, minHeight = 64)
        assertTrue(limits.supportsSize(64, 2160))
        val tall = VideoEncoderLimits(4096, 2160, minWidth = 720, minHeight = 480)
        assertTrue(tall.supportsSize(1280, 720))
        assertTrue(tall.supportsSize(720, 1280))
        assertFalse(tall.supportsSize(640, 480))
    }

    @Test
    fun `round-up stays when the encoder accepts it`() {
        assertEquals(1920 to 1088, EncoderConfigPolicy.alignWithinLimits(1920, 1080, 16, 16, null))
        assertEquals(1920 to 1088, EncoderConfigPolicy.alignWithinLimits(1920, 1080, 16, 16, VideoEncoderLimits(4096, 2160)))
        assertEquals(1920 to 1080, EncoderConfigPolicy.alignWithinLimits(1920, 1080, 2, 2, capped1080))
    }

    @Test
    fun `round-down keeps the export possible when round-up would exceed the encoder`() {
        assertEquals(1920 to 1072, EncoderConfigPolicy.alignWithinLimits(1920, 1080, 16, 16, capped1080))
        assertEquals(1072 to 1920, EncoderConfigPolicy.alignWithinLimits(1080, 1920, 16, 16, capped1080))
        // Only the offending dimension is rounded down when that is enough.
        assertEquals(1920 to 1072, EncoderConfigPolicy.alignWithinLimits(1920, 1080, 16, 16, VideoEncoderLimits(1920, 1080)))
        assertEquals(1280 to 720, EncoderConfigPolicy.alignWithinLimits(1280, 720, 16, 16, VideoEncoderLimits(1280, 720)))
    }

    @Test
    fun `nothing aligned fits gives the round-up pair for the gate to report`() {
        val tiny = VideoEncoderLimits(maxWidth = 1000, maxHeight = 1000, minWidth = 900, minHeight = 900)
        assertEquals(1920 to 1088, EncoderConfigPolicy.alignWithinLimits(1920, 1080, 16, 16, tiny))
    }

    @Test
    fun `the size gate names a too-small output instead of failing mid-encode`() {
        val limits = VideoEncoderLimits(1920, 1080, minWidth = 128, minHeight = 128)
        val problem = ExportSettings().sizeProblemForOutputSize(224, 128, limits)
        assertNull(problem)
        val small = ExportSettings().sizeProblemForOutputSize(214, 120, limits)!!
        assertTrue(small, small.contains("below this encoder's minimum"))
        val big = ExportSettings().sizeProblemForOutputSize(3840, 2160, limits)!!
        assertTrue(big, big.contains("exceeds this device's encoder limit"))
    }

    @Test
    fun `canvas fit keeps the canvas aspect inside a differently shaped target`() {
        val vp = CanvasFit.viewport(1920, 1080, 1920, 1088)
        assertEquals(1920, vp.width)
        assertEquals(1080, vp.height)
        assertEquals(0, vp.x)
        assertEquals(4, vp.y)
        assertFalse(vp.isFull)
        // Exact and near-exact aspects use the whole target (no one-pixel bars).
        assertTrue(CanvasFit.viewport(1920, 1080, 1920, 1080).isFull)
        assertTrue(CanvasFit.viewport(1920, 1080, 1280, 720).isFull)
        assertTrue(CanvasFit.viewport(1920, 1080, 1281, 720).isFull)
        // A portrait canvas in a landscape target is pillarboxed and centered.
        val pillar = CanvasFit.viewport(1080, 1920, 1920, 1088)
        assertEquals(612, pillar.width)
        assertEquals(1088, pillar.height)
        assertEquals((1920 - 612) / 2, pillar.x)
        assertEquals(0, pillar.y)
        // Malformed inputs: the full target.
        assertEquals(CanvasFit.Viewport(0, 0, 1920, 1088), CanvasFit.viewport(0, 0, 1920, 1088))
        assertEquals(CanvasFit.Viewport(0, 0, 0, 0), CanvasFit.viewport(1920, 1080, 0, 0))
    }
}
