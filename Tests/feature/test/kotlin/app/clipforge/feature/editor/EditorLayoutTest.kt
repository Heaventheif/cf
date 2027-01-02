package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The editor's zone arithmetic: the bottom zone (timeline or tool sheet + strip) is fixed so the
 * preview never resizes, the strip divides the width into equal cells, and the zoom stepper moves
 * in proportional steps.
 */
class EditorLayoutTest {

    @Test
    fun `on a small phone the zone keeps a full-width 16 by 9 preview`() {
        // 512dp below the top bar, 360dp wide: the preview keeps 360 * 9/16 = 202.5dp and at
        // least half the height (256dp) — the larger of the two floors wins.
        assertEquals(
            256f,
            EditorLayout.zoneHeight(512f, EditorLayout.previewMinHeight(360f)),
            1e-4f,
        )
    }

    @Test
    fun `on a tall phone the zone is capped so the preview grows`() {
        // 676dp: the preview minimum would leave 425dp for the zone, but the cap is 330dp.
        assertEquals(
            330f,
            EditorLayout.zoneHeight(676f, EditorLayout.previewMinHeight(360f)),
            1e-4f,
        )
    }

    @Test
    fun `the zone never drops below its minimum on a short or wide window`() {
        assertEquals(EditorLayout.minZoneHeight.value, EditorLayout.zoneHeight(300f, 180f), 1e-4f)
        // A wide window (landscape) asks for a 450dp preview the height cannot give.
        assertEquals(EditorLayout.minZoneHeight.value, EditorLayout.zoneHeight(400f, 450f), 1e-4f)
    }

    @Test
    fun `the preview minimum is a full-width 16 by 9 frame with an absolute floor`() {
        assertEquals(202.5f, EditorLayout.previewMinHeight(360f), 1e-4f)
        assertEquals(180f, EditorLayout.previewMinHeight(200f), 1e-4f)
    }

    @Test
    fun `strip cells follow the width and stay within bounds`() {
        assertEquals(5, EditorLayout.stripCells(360f, hasLeadingChip = true))
        assertEquals(6, EditorLayout.stripCells(360f, hasLeadingChip = false))
        assertEquals(4, EditorLayout.stripCells(320f, hasLeadingChip = true))
        assertEquals(EditorLayout.MIN_CELLS, EditorLayout.stripCells(120f, hasLeadingChip = false))
        assertEquals(EditorLayout.MAX_CELLS, EditorLayout.stripCells(600f, hasLeadingChip = false))
    }

    @Test
    fun `zoom steps are proportional and clamped`() {
        assertEquals(1f / 0.9f, EditorLayout.stepZoom(1f, zoomIn = true), 1e-6f)
        assertEquals(0.9f, EditorLayout.stepZoom(1f, zoomIn = false), 1e-6f)
        assertEquals(3f / 0.9f, EditorLayout.stepZoom(3f, zoomIn = true), 1e-6f)
        // At the limits the stepper stays put.
        assertEquals(
            EditorLayout.MIN_ZOOM,
            EditorLayout.stepZoom(EditorLayout.MIN_ZOOM, zoomIn = false),
            1e-6f,
        )
        assertEquals(
            EditorLayout.MAX_ZOOM,
            EditorLayout.stepZoom(EditorLayout.MAX_ZOOM, zoomIn = true),
            1e-6f,
        )
    }

    @Test
    fun `a tiny zoom still moves by the minimum step`() {
        assertEquals(0.12f, EditorLayout.stepZoom(0.1f, zoomIn = true), 1e-6f)
    }

    @Test
    fun `zoom percent is whole and never zero`() {
        assertEquals(100, EditorLayout.zoomPercent(1f))
        assertEquals(250, EditorLayout.zoomPercent(2.5f))
        assertEquals(1, EditorLayout.zoomPercent(0.004f))
    }

    @Test
    fun `fit zoom matches the timeline's own fit derivation`() {
        val base = 60f
        assertEquals(
            fitZoomMultiplier(10_000_000L, viewportWidthPx = 360f, basePxPerSecond = base),
            EditorLayout.fitZoom(10_000_000L, viewportPx = 360f, basePxPerSecond = base),
            1e-6f,
        )
    }
}
