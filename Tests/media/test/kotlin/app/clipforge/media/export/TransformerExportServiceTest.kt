package app.clipforge.media.export

import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TransformerExportServiceTest: unit tests for the TIMING correctness of the export path —
 * cross-track overlap detection and gap semantics.
 */
class TransformerExportServiceTest {

    private fun seg(
        id: String,
        track: Int,
        startUs: Long,
        endUs: Long,
    ) = TimelineRenderPlan.Segment(
        clipId = id, uri = "content://x/$id", trackIndex = track,
        startUs = startUs, endUs = endUs,
        sourceInUs = 0L, sourceOutUs = endUs - startUs,
        speed = 1.0, volume = null,
    )

    // overlap detection: true interval intersection

    @Test
    fun `no overlap - sequential clips on different tracks`() {
        val segs = listOf(seg("a", 0, 0, 2_000_000), seg("b", 1, 2_000_000, 4_000_000))
        assertTrue(TransformerExportService.crossTrackOverlapsStatic(segs).isEmpty())
    }

    @Test
    fun `real overlap across tracks is detected`() {
        val segs = listOf(seg("a", 0, 0, 2_000_000), seg("b", 1, 1_000_000, 3_000_000))
        val hit = TransformerExportService.crossTrackOverlapsStatic(segs)
        assertEquals(setOf("a", "b"), hit.map { it.clipId }.toSet())
    }

    @Test
    fun `sub-second overlap is detected - old bucket code missed it`() {
        val segs = listOf(seg("a", 0, 0, 1_000_100), seg("b", 1, 1_000_000, 1_000_200))
        val hit = TransformerExportService.crossTrackOverlapsStatic(segs)
        assertEquals(setOf("a", "b"), hit.map { it.clipId }.toSet())
    }

    @Test
    fun `overlap straddling a bucket boundary is detected`() {
        // Old bug: starts 900ms and 1.1s fell into DIFFERENT 1s buckets, so the bucket check saw each
        // bucket as single-track and reported no overlap even though the intervals really intersect.
        val segs = listOf(seg("a", 0, 0, 1_500_000), seg("b", 1, 1_100_000, 2_000_000))
        val hit = TransformerExportService.crossTrackOverlapsStatic(segs)
        assertEquals(setOf("a", "b"), hit.map { it.clipId }.toSet())
    }

    @Test
    fun `touching intervals - end equals start - do NOT overlap`() {
        // Half-open [start, end): a ends exactly where b starts → no overlap.
        val segs = listOf(seg("a", 0, 0, 1_000_000), seg("b", 1, 1_000_000, 2_000_000))
        assertTrue(TransformerExportService.crossTrackOverlapsStatic(segs).isEmpty())
    }

    @Test
    fun `overlap within the SAME track is not cross-track - not flagged here`() {
        // Same-track overlap is the plan's "first started wins" policy, not a
        // cross-track conflict; the export renders the winner.
        val segs = listOf(seg("a", 0, 0, 2_000_000), seg("b", 0, 1_000_000, 3_000_000))
        assertTrue(TransformerExportService.crossTrackOverlapsStatic(segs).isEmpty())
    }

    @Test
    fun `three tracks pairwise disjoint - no overlap`() {
        val segs = listOf(
            seg("a", 0, 0, 1_000_000),
            seg("b", 1, 1_000_000, 2_000_000),
            seg("c", 2, 2_000_000, 3_000_000),
        )
        assertTrue(TransformerExportService.crossTrackOverlapsStatic(segs).isEmpty())
    }

    @Test
    fun `clips on a later track only - no first-track clips needed`() {
        // The export must handle projects whose clips live on track 2+.
        val segs = listOf(seg("only", 1, 5_000_000, 8_000_000))
        assertTrue(TransformerExportService.crossTrackOverlapsStatic(segs).isEmpty())
    }

    // gap semantics: output timeline == timeline (no compaction)

    @Test
    fun `gap in the middle - plan duration includes the gap`() {
        val segs = listOf(seg("a", 0, 0, 2_000_000), seg("b", 0, 5_000_000, 7_000_000))
        val plan = TimelineRenderPlan(segments = segs, voices = emptyList(), missingSourceRefs = emptyList())
        assertEquals(7_000_000L, plan.durationUs)
        assertTrue(plan.inGap(3_500_000))   // inside the 3s gap
    }

    @Test
    fun `gap at the start - plan duration counts from zero`() {
        val segs = listOf(seg("a", 0, 4_000_000, 6_000_000))
        val plan = TimelineRenderPlan(segments = segs, voices = emptyList(), missingSourceRefs = emptyList())
        assertEquals(6_000_000L, plan.durationUs)
        assertTrue(plan.inGap(1_000_000))
    }

    @Test
    fun `adjacent clips no gap - duration is the exact sum`() {
        val segs = listOf(seg("a", 0, 0, 2_000_000), seg("b", 0, 2_000_000, 4_000_000))
        val plan = TimelineRenderPlan(segments = segs, voices = emptyList(), missingSourceRefs = emptyList())
        assertEquals(4_000_000L, plan.durationUs)
        assertTrue(!plan.inGap(1_000_000))
        assertTrue(!plan.inGap(3_000_000))
    }

    @Test
    fun `gap at the end - trailing space counts toward duration`() {
        // Text/subtitles may live in the trailing gap; duration keeps it.
        val segs = listOf(seg("a", 0, 0, 2_000_000))
        val plan = TimelineRenderPlan(
            segments = segs,
            voices = listOf(
                TimelineRenderPlan.Voice(
                    clipId = "v", uri = "content://x/v", trackIndex = 0,
                    startUs = 2_000_000, endUs = 6_000_000,
                    sourceInUs = 0, sourceOutUs = 4_000_000, speed = 1.0,
                    clip = app.clipforge.core.model.project.AudioClip(
                        id = "v", trackId = "t", sourceRef = "s",
                        sourceInUs = 0, sourceOutUs = 4_000_000,
                        timelineStartUs = 2_000_000,
                    ),
                    trackMuted = false,
                ),
            ),
            missingSourceRefs = emptyList(),
        )
        assertEquals(6_000_000L, plan.durationUs)
    }

    // output-duration tolerance policy (documented)

    @Test
    fun `frame-rate tolerance is 3 frames bounded to 42ms up to 500ms`() {
        assertEquals(100_000L, OutputValidator.toleranceForFps(30))   // 3 frames at 30fps
        assertEquals(50_000L, OutputValidator.toleranceForFps(60))   // 3 frames at 60fps
        assertEquals(120_000L, OutputValidator.toleranceForFps(25))
        // Bounds: fps 5 → 600ms capped at 500ms; fps 200 → 15ms floored at ~42ms.
        assertEquals(500_000L, OutputValidator.toleranceForFps(5))
        assertEquals(41_666L, OutputValidator.toleranceForFps(200))
    }
}
