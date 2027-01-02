package app.clipforge.media.export

import app.clipforge.core.model.timeline.Fps
import org.junit.Assert.assertEquals
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

/**
 * The FPS the Transformer path hands to Media3's FrameDropEffect — the frame-grid alignment
 * for the export's output rate.
 *
 * THE defect: buildVideoItem passed settings.effectiveNominalFps (the NOMINAL INTEGER —
 * 29.97 → 30, 23.976 → 24), so an NTSC export dropped frames against the WRONG grid: over a
 * minute, 29.97 fps content loses ~2 extra frames (30 fps grid) and every cut lands one grid
 * slot off. The FrameDropEffect must receive the EXACT rate as a float —
 * settings.effectiveFps.fpsDouble.toFloat() — which is what [TransformerExportService.frameDropFps]
 * now returns.
 */
class TransformerFrameDropFpsTest {

    // ───────────────────── NTSC rates: the exact rational, not the nominal ─────────────────────

    @Test
    fun `ntsc 30000 of 1001 passes the exact 2997 rate`() {
        val settings = ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO, resolvedAutoFps = Fps.NTSC_29_97)
        assertEquals(30_000f / 1001f, TransformerExportService.frameDropFps(settings), 1e-4f)
        // NOT the nominal 30 — the old behavior off by ~0.1% (2 frames/minute).
        assertEquals(29.97f, TransformerExportService.frameDropFps(settings), 0.01f)
    }

    @Test
    fun `ntsc 24000 of 1001 passes the exact 23976 rate`() {
        val settings = ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO, resolvedAutoFps = Fps.NTSC_23_976)
        assertEquals(24_000f / 1001f, TransformerExportService.frameDropFps(settings), 1e-4f)
        assertEquals(23.976f, TransformerExportService.frameDropFps(settings), 0.01f)
    }

    @Test
    fun `manual ntsc rates pass through exactly`() {
        // The manual mode stores the rate as the integer field — a manual 30 is EXACTLY 30
        // (no NTSC guess); AUTO is the mode that resolves probed rationals.
        val settings = ExportSettings(fpsMode = ExportSettings.FpsMode.MANUAL, fps = 30)
        assertEquals(30f, TransformerExportService.frameDropFps(settings), 1e-6f)
    }

    // ───────────────────── integer rates unchanged ─────────────────────

    @Test
    fun `integer rates pass the exact value`() {
        listOf(24, 25, 30, 60).forEach { fps ->
            val settings = ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO, resolvedAutoFps = Fps.of(fps))
            assertEquals("fps $fps", fps.toFloat(), TransformerExportService.frameDropFps(settings), 1e-6f)
        }
    }

    @Test
    fun `auto without resolution falls back to the manual rate`() {
        // Unresolved AUTO (no probed rate yet): the effective rate is the fps field.
        val settings = ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO, fps = 24)
        assertEquals(24f, TransformerExportService.frameDropFps(settings), 1e-6f)
    }

    // ───────────────────── the skew this fix removes ─────────────────────

    @Test
    fun `nominal vs exact diverges by two frames per minute at ntsc`() {
        // The documented magnitude: a 30 fps grid over 60 s of 29.97 fps content holds
        // 1800 slots but the source has 1798.2 frames — the FrameDropEffect fed 30f would
        // misalign every slot after the first seconds. Fed 29.97f it aligns exactly.
        val exact = 30_000f / 1001f
        val perMinuteExact = exact * 60f
        val perMinuteNominal = 30f * 60f
        assertEquals(1.8f, perMinuteNominal - perMinuteExact, 0.05f)
    }
}
