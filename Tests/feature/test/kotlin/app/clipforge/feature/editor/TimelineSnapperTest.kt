package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure snap engine tests. Threshold is expressed in px and converted with the scale, so the
 * numbers below use 18 px @ 60 px/s (= 300,000 µs) and a second zoom level to pin the
 * scale-awareness.
 */
class TimelineSnapperTest {

    private val thresholdPx = 18f
    private val pxPerSecond = 60f                 // 18 px → 300,000 µs

    private fun snap(
        start: Float,
        end: Float,
        points: List<Long>,
        scalePx: Float = pxPerSecond,
        selfEdges: LongArray = LongArray(0),
    ) = TimelineSnapper.snap(start, end, points, thresholdPx, scalePx, selfEdges)

    // --- self-edge exclusion (the shared target list may contain them) ---

    @Test
    fun `a clip never snaps to its own current edges`() {
        // The dragged clip [1s, 3s) sits with its own start EXACTLY on 1s — a self-snap would glue
        // the clip in place. With the shared target list containing 1s (its own edge), the snapper
        // must skip it.
        val r = snap(
            start = 1_000_000f, end = 3_000_000f,
            points = listOf(1_000_000L, 3_000_000L, 5_000_000L),
            selfEdges = longArrayOf(1_000_000L, 3_000_000L),
        )
        assertEquals("no self-snap: the clip stays free", 1_000_000f, r.startUs, 0.001f)
        assertNull(r.snapPointUs)
    }

    @Test
    fun `self-exclusion still snaps to OTHER clips inside the radius`() {
        // Self edges excluded; the neighbour at 1.2s stays a live target.
        val r = snap(
            start = 1_000_000f, end = 3_000_000f,
            points = listOf(1_000_000L, 1_200_000L, 3_000_000L),
            selfEdges = longArrayOf(1_000_000L, 3_000_000L),
        )
        assertEquals(1_200_000f, r.startUs, 0.001f)
        assertEquals(1_200_000L, r.snapPointUs)
    }

    @Test
    fun `no self edges given keeps the old behaviour exactly`() {
        // The default (empty selfEdges) is the exact pre-Phase-2 semantics: every point is a target.
        val r = snap(start = 1_000_000f, end = 3_000_000f, points = listOf(1_000_000L))
        assertEquals(1_000_000f, r.startUs, 0.001f)
        assertEquals(1_000_000L, r.snapPointUs)
    }

    @Test
    fun `start snaps to the nearest point within the threshold`() {
        val r = snap(start = 1_100_000f, end = 3_100_000f, points = listOf(1_000_000L))
        assertEquals(1_000_000f, r.startUs, 0.001f)
        assertEquals(1_000_000L, r.snapPointUs)
    }

    @Test
    fun `no snap when every point is beyond the threshold`() {
        // 400,000 µs away > 300,000 µs radius: free.
        val r = snap(start = 1_400_000f, end = 3_400_000f, points = listOf(1_000_000L))
        assertEquals(1_400_000f, r.startUs, 0.001f)
        assertNull(r.snapPointUs)
    }

    @Test
    fun `end edge snaps and shifts the whole clip`() {
        // Clip [5s, 7s): its END is 50,000 µs past the point at 6.95s — the
        // trailing edge catches it, so the whole clip shifts −50,000 µs.
        val r = snap(start = 5_000_000f, end = 7_000_000f, points = listOf(6_950_000L))
        assertEquals(4_950_000f, r.startUs, 0.001f)
        assertEquals(6_950_000L, r.snapPointUs)
    }

    @Test
    fun `the closer edge wins between start and end`() {
        // Start is 200,000 µs from 1.2s; end is 100,000 µs from 2.9s — the end is closer, so the
        // end-edge snap wins: the whole clip shifts −100,000 µs and the guide sits at 2.9s.
        val r = snap(start = 1_000_000f, end = 3_000_000f, points = listOf(1_200_000L, 2_900_000L))
        assertEquals(900_000f, r.startUs, 0.001f)
        assertEquals(2_900_000L, r.snapPointUs)
    }

    @Test
    fun `start wins when it is the closer edge`() {
        val r = snap(start = 1_000_000f, end = 3_000_000f, points = listOf(900_000L, 3_500_000L))
        assertEquals(900_000f, r.startUs, 0.001f)
        assertEquals(900_000L, r.snapPointUs)
    }

    @Test
    fun `nearest of several within-threshold points wins`() {
        val r = snap(
            start = 2_000_000f, end = 4_000_000f,
            points = listOf(1_800_000L, 2_150_000L, 3_500_000L),
        )
        assertEquals(2_150_000f, r.startUs, 0.001f)
        assertEquals(2_150_000L, r.snapPointUs)
    }

    @Test
    fun `empty snap points keep the candidate untouched`() {
        val r = snap(start = 1_234_567f, end = 3_234_567f, points = emptyList())
        assertEquals(1_234_567f, r.startUs, 0.001f)
        assertNull(r.snapPointUs)
    }

    @Test
    fun `threshold scales with the px-per-second zoom`() {
        val zoomed = snap(start = 1_200_000f, end = 3_200_000f, points = listOf(1_000_000L), scalePx = 120f)
        assertNull(zoomed.snapPointUs)
        // …but at 30 px/s the same 18 px is 600,000 µs, so it does.
        val shrunk = snap(start = 1_200_000f, end = 3_200_000f, points = listOf(1_000_000L), scalePx = 30f)
        assertEquals(1_000_000L, shrunk.snapPointUs)
        assertEquals(1_000_000f, shrunk.startUs, 0.001f)
    }


    @Test
    fun `exactly-at-radius does not snap`() {
        // Distance == threshold: strict "<" keeps the clip free (the clip is
        // measurably ON the edge of the pull zone, not inside it).
        val r = snap(start = 1_300_000f, end = 3_300_000f, points = listOf(1_000_000L))
        assertNull(r.snapPointUs)
        assertEquals(1_300_000f, r.startUs, 0.001f)
    }
}
