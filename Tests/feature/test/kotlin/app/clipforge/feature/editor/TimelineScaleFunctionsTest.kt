package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Test

/** The width-cap math itself now lives in TimelineScale.kt. */
class TimelineScaleFunctionsTest {
    @Test
    fun widthIsRawBelowTheCapAndExactlyTheCapAbove() {
        // 60 s at 60 px/s → (60+1)*60 = 3,660 px
        assertEquals(3_660f, timelineWidthPx(60_000_000L, 60f), 0.01f)
        // 30 min at 2,400 px/s would be 4.3M px → capped
        assertEquals(MAX_TIMELINE_PX.toFloat(), timelineWidthPx(1_800_000_000L, 2_400f), 0.01f)
    }

    @Test
    fun effectiveScaleTimesContentSecondsEqualsWidth() {
        val d = 1_800_000_000L
        val eff = effectivePxPerSecondPx(d, 2_400f)
        assertEquals(timelineWidthPx(d, 2_400f), eff * 1_801f, 0.5f)
    }

    @Test
    fun emptyTimelineUsesTheTenSecondFloor() {
        assertEquals(660f, timelineWidthPx(0L, 60f), 0.01f)
        assertEquals(60f, effectivePxPerSecondPx(0L, 60f), 0.001f)
    }
}
