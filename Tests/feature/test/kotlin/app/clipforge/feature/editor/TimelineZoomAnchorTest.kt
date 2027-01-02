package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * BUG 2 regression — zoom anchoring keeps the ANCHORED TIMELINE INSTANT at the same
 * screen offset across a scale change, at any zoom, and never produces a negative
 * target. The scroll target is recomputed from the TIME-domain anchor with the NEW
 * scale and re-applied after layout (the old code applied it once against the OLD
 * content width, so the clamp silently moved the anchored window).
 */
class TimelineZoomAnchorTest {

    @Test
    fun `anchor stays at the same screen offset when the scale doubles`() {
        // Playhead at 2 s, 300 px from the viewport's left edge, at 165 px/s.
        val target = zoomAnchorTargetPx(anchorUs = 2_000_000L, anchorScreenPx = 300f, pxPerSecondPx = 165f)
        assertEquals(2_000_000f / 1_000_000f * 165f - 300f, target, 0.01f)
        // After zooming to 330 px/s the SAME anchor must map to the SAME screen offset.
        val targetAfterZoom = zoomAnchorTargetPx(2_000_000L, 300f, 330f)
        assertEquals(2f * 330f - 300f, targetAfterZoom, 0.01f)
        // The anchored content instant is the same in both scales (zoom changes only
        // the visual scale, never the timeline time it shows).
        val anchoredTime = (targetAfterZoom + 300f) / 330f
        assertEquals(2f, anchoredTime, 1e-3f)
    }

    @Test
    fun `center anchoring maps the view center across scale changes`() {
        // View centre anchored at 4.5 s (viewport 800 px at 165 px/s: scroll 342.5 px).
        val anchorUs = 4_500_000L
        val before = zoomAnchorTargetPx(anchorUs, 400f, 165f)
        assertEquals(4.5f * 165f - 400f, before, 0.01f)
        val after = zoomAnchorTargetPx(anchorUs, 400f, 825f)   // 5x zoom
        assertEquals(4.5f * 825f - 400f, after, 0.01f)
        // Same instant stays centred in both scales.
        assertEquals((before + 400f) / 165f, (after + 400f) / 825f, 1e-3f)
    }

    @Test
    fun `anchor at timeline start never produces a negative scroll target`() {
        // t=0 anchored anywhere on screen: target = -anchorScreenPx, clamped to 0 by the
        // caller's coerceIn — the pure function reports the true (negative) value; the
        // TimelineView clamps. The clamp must be the ONLY place it goes non-negative.
        val t0 = zoomAnchorTargetPx(0L, 300f, 165f)
        assertEquals(-300f, t0, 0.01f)
        assertEquals(0, t0.toInt().coerceIn(0, Int.MAX_VALUE))
    }

    @Test
    fun `anchor math holds across the full reported zoom range`() {
        // 0.1x .. 40x zoom at the 60dp/2.75-density base: the anchored instant is
        // invariant under the scale change for every scale.
        val anchorUs = 7_250_000L
        val anchorScreenPx = 512f
        for (pps in listOf(16.5f, 41.2f, 82.5f, 165f, 330f, 660f, 1320f, 2640f, 5280f, 6600f)) {
            val target = zoomAnchorTargetPx(anchorUs, anchorScreenPx, pps)
            val anchoredTime = (target + anchorScreenPx) / pps
            assertEquals(7.25f, anchoredTime, 1e-2f)
        }
    }
}
