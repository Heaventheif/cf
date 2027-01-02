package app.clipforge.media.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6: PreviewStatsTracker owns the render statistics window and publish throttle that
 * used to be scattered across GlPreviewController.tick()/closeStatsWindow().
 */
class PreviewStatsTrackerTest {

    @Test
    fun `publish throttle announces the first frame then at most every 250 ms`() {
        val stats = PreviewStatsTracker()
        assertTrue("first presented frame must publish at once", stats.onPresented(1_000L))
        assertFalse("frame within 250 ms must not publish", stats.onPresented(1_100L))
        assertFalse("exactly 250 ms is still inside the cap", stats.onPresented(1_250L))
        assertTrue("past 250 ms must publish", stats.onPresented(1_251L))
        assertFalse(stats.onPresented(1_400L))
        assertTrue(stats.onPresented(1_502L))
        assertEquals(6L, stats.totalPresented)
    }

    @Test
    fun `playing window closes after one second and reports frames drops and average render time`() {
        val stats = PreviewStatsTracker()
        stats.onPresented(0L)
        // First frame starts the window at nowMs = 1_000.
        assertNull(stats.onPlayingFrame(dropped = 1, renderNanos = 4_000_000L, nowMs = 1_000L))
        assertNull(stats.onPlayingFrame(dropped = 0, renderNanos = 2_000_000L, nowMs = 1_500L))
        val summary = stats.onPlayingFrame(dropped = 2, renderNanos = 6_000_000L, nowMs = 2_000L)
        assertEquals(3, summary!!.frames)
        assertEquals(3, summary.dropped)
        assertEquals(4.0, summary.avgRenderMs, 1e-9)
        assertEquals(3L, stats.totalDropped)

        // The next window starts at the close instant (2_000 ms) and is empty until fed.
        assertNull(stats.onPlayingFrame(dropped = 0, renderNanos = 1_000_000L, nowMs = 2_500L))
        val next = stats.onPlayingFrame(dropped = 0, renderNanos = 1_000_000L, nowMs = 3_000L)
        assertEquals(2, next!!.frames)
        assertEquals(0, next.dropped)
        assertEquals(1.0, next.avgRenderMs, 1e-9)
        assertEquals(3L, stats.totalDropped)
    }

    @Test
    fun `paused frames do not enter the playing window or dropped totals`() {
        val stats = PreviewStatsTracker()
        // Simulate the controller only calling onPlayingFrame while playing: presented paused
        // frames update totalPresented only.
        stats.onPresented(100L)
        stats.onPresented(1_000L)
        assertEquals(2L, stats.totalPresented)
        assertEquals(0L, stats.totalDropped)
        assertNull(stats.onPlayingFrame(0, 1_000_000L, 2_000L))
    }
}
