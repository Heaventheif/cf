package app.clipforge.media.preview.core

import org.junit.Assert.*
import org.junit.Test

class DecoderBudgetTest {
    @Test fun unknown_device_uses_conservative_default() = assertEquals(4L, DecoderBudget.compute(null, 6).toLong())
    @Test fun vendor_reports_32_is_clamped_to_hard_cap() = assertEquals(4L, DecoderBudget.compute(32, 6).toLong())
    @Test fun low_end_device_with_two_instances_gets_one() = assertEquals(1L, DecoderBudget.compute(2, 6).toLong())
    @Test fun headroom_slot_is_kept() = assertEquals(2L, DecoderBudget.compute(3, 6).toLong())
    @Test fun governor_cap_wins_when_lower() = assertEquals(3L, DecoderBudget.compute(32, 3).toLong())
    @Test fun never_below_one() { assertEquals(1L, DecoderBudget.compute(0, 0).toLong()); assertEquals(1L, DecoderBudget.compute(1, 6).toLong()) }
}
