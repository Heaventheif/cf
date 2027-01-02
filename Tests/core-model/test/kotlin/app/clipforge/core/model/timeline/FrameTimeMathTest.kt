package app.clipforge.core.model.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FrameTimeMath: exact one-frame edits at every rate, NTSC included. */
class FrameTimeMathTest {

    private fun us(s: Double) = (s * 1_000_000).toLong()

    // frame duration

    @Test
    fun duration_integerRates() {
        // 1e6/24 = 41666.67 → ceil 41667 (never steps past a boundary).
        assertEquals(41_667L, FrameTimeMath.frameDurationUs(24))
        assertEquals(us(1.0 / 25.0), FrameTimeMath.frameDurationUs(25))   // exact: 40000
        assertEquals(33_334L, FrameTimeMath.frameDurationUs(30))   // ceil of 33333.33
        assertEquals(us(1.0 / 50.0), FrameTimeMath.frameDurationUs(50))   // exact: 20000
        assertEquals(16_667L, FrameTimeMath.frameDurationUs(60))   // ceil of 16666.67
    }

    @Test
    fun duration_ntscRates_useExactRational() {
        // 30000/1001 ≈ 29.97 fps → period 1001/30 µs = 33366.67 → ceil 33367.
        assertEquals(33_367L, FrameTimeMath.frameDurationUs(30_000, 1001))
        // 24000/1001 → period 1001/24 = 41.708… ms → 41_709 µs.
        assertEquals(41_709L, FrameTimeMath.frameDurationUs(24_000, 1001))
    }

    // index / start round trip

    @Test
    fun indexThenStart_roundTrips() {
        listOf(24, 25, 30, 50, 60).forEach { fps ->
            for (i in 0L..200L) {
                val start = FrameTimeMath.frameStartUs(i, fps)
                assertEquals("fps=$fps i=$i", i, FrameTimeMath.frameIndexAt(start, fps))
            }
        }
    }

    @Test
    fun indexThenStart_roundTrips_ntsc() {
        for (i in 0L..200L) {
            val start = FrameTimeMath.frameStartUs(i, 30_000, 1001)
            assertEquals(i, FrameTimeMath.frameIndexAt(start, 30_000, 1001))
        }
    }

    // snapping

    @Test
    fun snapToFrame_neverLandsBetweenFrames() {
        val fps = 30
        val d = FrameTimeMath.frameDurationUs(fps)   // 33334 (ceil of 1/30 s)
        assertEquals(0L, FrameTimeMath.snapToFrame(0, fps))
        assertEquals(0L, FrameTimeMath.snapToFrame(d - 1, fps))
        assertEquals(d, FrameTimeMath.snapToFrame(d, fps))
        // The ceil period makes frame starts 0, d, 2d-1…: the SECOND frame
        // start is 33334·2-1 = 66667 (compensating the 0.33 µs overshoot).
        val second = FrameTimeMath.frameStartUs(2, fps)
        assertEquals(second, FrameTimeMath.snapToFrame(2 * d - 1, fps))
    }

    @Test
    fun oneFrameStep_isAtMostOneCeiledPeriod() {
        listOf(24, 25, 30, 50, 60).forEach { fps ->
            val d = FrameTimeMath.frameDurationUs(fps)
            var idx = 0L
            var t = 0L
            repeat(100) {
                // Stepping from a frame START: the next frame start is one
                // index further (this is exactly what the ±1 frame buttons do).
                val nextIdx = idx + 1
                val next = FrameTimeMath.frameStartUs(nextIdx, fps)
                assertEquals(nextIdx, FrameTimeMath.frameIndexAt(next, fps))
                assertTrue("fps=$fps step #$it", next > t)
                idx = nextIdx
                t = next
            }
        }
    }

    // rational conversion

    @Test
    fun rational_ntscDoublesAreExact() {
        assertEquals(30_000 to 1001, FrameTimeMath.rational(29.97))
        assertEquals(24_000 to 1001, FrameTimeMath.rational(23.976))
        assertEquals(60_000 to 1001, FrameTimeMath.rational(59.94))
    }

    @Test
    fun rational_integerDoublesStayInteger() {
        assertEquals(24 to 1, FrameTimeMath.rational(24.0))
        assertEquals(25 to 1, FrameTimeMath.rational(25.0))
        assertEquals(30 to 1, FrameTimeMath.rational(30.0))
        assertEquals(50 to 1, FrameTimeMath.rational(50.0))
        assertEquals(60 to 1, FrameTimeMath.rational(60.0))
    }

    @Test
    fun rational_garbageFallsBackTo30() {
        assertEquals(30 to 1, FrameTimeMath.rational(0.0))
        assertEquals(30 to 1, FrameTimeMath.rational(Double.NaN))
        assertEquals(30 to 1, FrameTimeMath.rational(-5.0))
    }

    // long timelines: no overflow

    @Test
    fun thirtyMinuteTimeline_indexMathDoesNotOverflow() {
        val t = us(30.0 * 60.0)   // 30 min
        val idx = FrameTimeMath.frameIndexAt(t, 60)
        assertEquals(30 * 60 * 60L, idx)   // 30 min × 60 fps = 108000 frames
        assertEquals(t, FrameTimeMath.frameStartUs(idx, 60))
    }

    // Plan R2/2.3: the export grid engine (ported from the media duplicates)

    @Test
    fun totalFrames_isCeilAndNeverZero() {
        assertEquals(150L, FrameTimeMath.totalFrames(5_000_000L, 30))
        assertEquals(150L, FrameTimeMath.totalFrames(4_999_000L, 30))   // 149.97 → 150
        assertEquals(151L, FrameTimeMath.totalFrames(5_001_000L, 30))   // 150.03 → 151
        assertEquals(1L, FrameTimeMath.totalFrames(0L, 30))
        assertEquals(1L, FrameTimeMath.totalFrames(-5L, 30))
        // NTSC: 3h * 30000/1001 = 323676.32 → 323677.
        assertEquals(323_677L, FrameTimeMath.totalFrames(3L * 3_600 * 1_000_000, 30_000, 1001))
    }

    @Test
    fun frameTimestamp_roundsToNearestMicroForever() {
        // 24 fps: frame 1 = 41666.67µs → 41667 (round), not 41666 (floor).
        assertEquals(41_667L, FrameTimeMath.frameTimestampUs(1L, 24))
        // 30 fps: frame 152 = 5_066_666.67µs → 5_066_667.
        assertEquals(5_066_667L, FrameTimeMath.frameTimestampUs(152L, 30))
        // Integer-exact frames never move.
        assertEquals(1_000_000L, FrameTimeMath.frameTimestampUs(60L, 60))
        assertEquals(0L, FrameTimeMath.frameTimestampUs(0L, 30))
    }

    @Test
    fun ntsc2997_threeHoursNoDrift() {
        // The plan-2.3 property: frame N timestamp == round(N * 1001 * 1e6 / 30000).
        val threeHoursUs = 3L * 3_600 * 1_000_000
        val total = FrameTimeMath.totalFrames(threeHoursUs, 30_000, 1001)
        assertEquals(323_677L, total)
        for (n in listOf(1L, 2L, 3L, 7L, 100L, 9_999L, 100_000L, 323_676L)) {
            val expected = (n * 1001L * 1_000_000L + 15_000L) / 30_000L
            assertEquals("frame $n", expected, FrameTimeMath.frameTimestampUs(n, 30_000, 1001))
            assertEquals("pts $n", expected, FrameTimeMath.videoPtsUs(n, 30_000, 1001))
        }
        // The last emitted frame is strictly inside the timeline.
        assertTrue(FrameTimeMath.frameTimestampUs(total - 1L, 30_000, 1001) < threeHoursUs)
    }

    @Test
    fun videoPts_strictlyMonotonicAtNtscRate() {
        var prev = -1L
        for (n in 0L until 5_000L) {
            val pts = FrameTimeMath.videoPtsUs(n, 30_000, 1001)
            assertTrue(pts > prev)
            prev = pts
        }
    }
}
