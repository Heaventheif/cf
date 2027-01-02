package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * a long timeline at high zoom produced a scrollable child ~544,868 px wide; Compose
 * Constraints cannot represent dimensions above ~2^18-1 px and measurement threw "Can't
 * represent a width of 544868 and height of 0 in Constraints" — the timeline panel disappeared
 * and the app crashed.
 */
class TimelineWidthCapTest {

    // Delegates to the PRODUCTION function (TimelineScale.kt) so the test cannot drift from
    // the UI.
    private fun effectivePxPerSecond(requestedPxPerSec: Float, durationSec: Float): Float =
        effectivePxPerSecondPx((durationSec * 1_000_000f).toLong(), requestedPxPerSec)

    @Test
    fun capIsFarBelowTheComposeConstraintLimit() {
        // Constraints max = 2^18-1 = 262,143. The cap (87,000) plus sibling
        // offsets must never exceed it.
        assertTrue(MAX_TIMELINE_PX * 3 < 262_143)
        assertEquals(87_000, MAX_TIMELINE_PX)
    }

    @Test
    fun deviceCrashCase_544868px_isNowCapped() {
        // 10-minute timeline at 90 px/s → (600+1)*90 = 54,090 px: fine. 10-minute timeline at ~908
        // px/s → 544,868 px: the measured crash value. After the fix the content width is the cap.
        val requested = 544_868f / 601f
        val rawPx = 601f * requested
        assertEquals(544_868f, rawPx, 1f)
        assertTrue(rawPx > MAX_TIMELINE_PX)
        val effective = effectivePxPerSecond(requested, 600f)
        // Content width = effective * (duration+1) = the cap, exactly.
        assertEquals(MAX_TIMELINE_PX.toFloat(), effective * 601f, 0.5f)
    }

    @Test
    fun normalTimelinesAreUnchanged() {
        // 60 s at 60 px/s → 3,660 px: well below the cap, scale untouched.
        assertEquals(60f, effectivePxPerSecond(60f, 60f), 0.001f)
        // 30 min at the default zoom (0.1x = 6 px/s) → 10,806 px: untouched.
        assertEquals(6f, effectivePxPerSecond(6f, 1_800f), 0.001f)
    }

    @Test
    fun extremeZoomOnLongProject_compressesInsteadOfCrashing() {
        val effective = effectivePxPerSecond(2_400f, 1_800f)
        assertEquals(MAX_TIMELINE_PX.toFloat() / 1_801f, effective, 0.5f)
        // The cap is scale-invariant: asking for twice the zoom still yields the SAME capped
        // scale. (The old "relative order" check compared two algebraically identical
        // expressions and could only fail for a zero scale.)
        assertEquals(effective, effectivePxPerSecond(4_800f, 1_800f), 1e-4f)
        // And the last second of the project still lands inside the capped width.
        assertTrue(1_800f * effective <= MAX_TIMELINE_PX.toFloat())
    }

    @Test
    fun minimumTenSecondFloorStillApplies() {
        // Short/empty timelines render at the 10 s floor.
        assertEquals(60f, effectivePxPerSecond(60f, 2f), 0.001f)
        val widthForShort = 11f * effectivePxPerSecond(60f, 2f)
        assertEquals(660f, widthForShort, 0.5f)
    }
}
