package app.clipforge.media.preview.core

import app.clipforge.core.model.settings.AppSettings
import org.junit.Assert.*
import org.junit.Test

/**
 * The PreviewTuning decision table (every previewQuality × performanceMode combination) and
 * the pure governor/budget seams it feeds.
 */
class PreviewTuningTest {

    private val Q = AppSettings.PreviewQuality.values()
    private val M = AppSettings.PerformanceMode.values()

    /** The full 3×3 decision table from PreviewTuning's KDoc, cell by cell. */
    @Test fun every_combination_matches_the_decision_table() {
        val expected = mapOf(
            // previewQuality to (performanceMode to tuning)
            AppSettings.PreviewQuality.LOW to mapOf(
                AppSettings.PerformanceMode.BALANCED to PreviewTuning(QualityGovernor.Quality.MEDIUM, 24, 3, 1280),
                AppSettings.PerformanceMode.QUALITY to PreviewTuning(QualityGovernor.Quality.MEDIUM, 30, 4, 1280),
                AppSettings.PerformanceMode.BATTERY to PreviewTuning(QualityGovernor.Quality.LOW, 24, 3, 1280),
            ),
            AppSettings.PreviewQuality.MEDIUM to mapOf(
                AppSettings.PerformanceMode.BALANCED to PreviewTuning(QualityGovernor.Quality.FULL, 12, 4, 1280),
                AppSettings.PerformanceMode.QUALITY to PreviewTuning(QualityGovernor.Quality.FULL, 30, 4, 1280),
                AppSettings.PerformanceMode.BATTERY to PreviewTuning(QualityGovernor.Quality.MEDIUM, 12, 3, 1280),
            ),
            AppSettings.PreviewQuality.HIGH to mapOf(
                AppSettings.PerformanceMode.BALANCED to PreviewTuning(QualityGovernor.Quality.FULL, 12, 4, 1920),
                AppSettings.PerformanceMode.QUALITY to PreviewTuning(QualityGovernor.Quality.FULL, 30, 4, 1920),
                AppSettings.PerformanceMode.BATTERY to PreviewTuning(QualityGovernor.Quality.MEDIUM, 12, 3, 1920),
            ),
        )
        for (q in Q) for (m in M) {
            assertEquals("$q+$m", expected.getValue(q).getValue(m), PreviewTuning.from(q, m))
        }
    }

    @Test fun defaults_medium_balanced_equal_todays_behaviour_exactly() {
        // AppSettingsDefaults.PreviewQuality.MEDIUM + PerformanceMode.BALANCED
        val tuning = PreviewTuning.from(
            AppSettings.PreviewQuality.MEDIUM,
            AppSettings.PerformanceMode.BALANCED,
        )
        assertEquals(QualityGovernor.Quality.FULL, tuning.baseQuality)      // governor cold start
        assertEquals(12, tuning.editTimeMaxFps)                            // the P0 ANR edit-time cap
        assertEquals(DecoderBudget.DEFAULT_HARD_CAP, tuning.decoderHardCap)// the budget's own default
        assertEquals(1280, tuning.longSideMax)                               // previewSize's default bound
        assertEquals(PreviewTuning.DEFAULT, tuning)
    }

    @Test fun battery_never_exceeds_30fps_edit_time() {
        for (q in Q) {
            val fps = PreviewTuning.from(q, AppSettings.PerformanceMode.BATTERY).editTimeMaxFps
            assertTrue("$q battery fps=$fps", fps <= 30)
        }
    }

    @Test fun quality_mode_keeps_the_full_decoder_cap_for_every_preview_quality() {
        for (q in Q) {
            val cap = PreviewTuning.from(q, AppSettings.PerformanceMode.QUALITY).decoderHardCap
            assertEquals("$q quality-mode cap", DecoderBudget.DEFAULT_HARD_CAP, cap)
        }
    }

    @Test fun low_preview_quality_reduces_render_scale_and_decoder_cap() {
        for (m in M) {
            val t = PreviewTuning.from(AppSettings.PreviewQuality.LOW, m)
            assertTrue("$m scale ${t.baseQuality.scale}", t.baseQuality.scale < 1.0f)
        }
        // 0.5x scale on BALANCED/QUALITY, 0.35x on BATTERY
        assertEquals(QualityGovernor.Quality.MEDIUM, PreviewTuning.from(AppSettings.PreviewQuality.LOW, AppSettings.PerformanceMode.BALANCED).baseQuality)
        assertEquals(QualityGovernor.Quality.LOW, PreviewTuning.from(AppSettings.PreviewQuality.LOW, AppSettings.PerformanceMode.BATTERY).baseQuality)
        // decoder cap reduced — except in QUALITY mode, which keeps the full cap by design
        assertEquals(3, PreviewTuning.from(AppSettings.PreviewQuality.LOW, AppSettings.PerformanceMode.BALANCED).decoderHardCap)
        assertEquals(3, PreviewTuning.from(AppSettings.PreviewQuality.LOW, AppSettings.PerformanceMode.BATTERY).decoderHardCap)
    }

    @Test fun high_quality_raises_only_the_render_long_side_bound() {
        val low = PreviewTuning.from(AppSettings.PreviewQuality.LOW, AppSettings.PerformanceMode.BALANCED)
        val medium = PreviewTuning.from(AppSettings.PreviewQuality.MEDIUM, AppSettings.PerformanceMode.BALANCED)
        val high = PreviewTuning.from(AppSettings.PreviewQuality.HIGH, AppSettings.PerformanceMode.BALANCED)
        assertTrue(high.longSideMax > medium.longSideMax)
        assertEquals(medium.baseQuality, high.baseQuality)
        assertEquals(medium.editTimeMaxFps, high.editTimeMaxFps)
        assertEquals(medium.decoderHardCap, high.decoderHardCap)
        assertEquals(low.longSideMax, medium.longSideMax)
    }

    @Test fun battery_also_steps_the_base_quality_and_decoder_cap_down() {
        for (q in Q) {
            val balanced = PreviewTuning.from(q, AppSettings.PerformanceMode.BALANCED)
            val battery = PreviewTuning.from(q, AppSettings.PerformanceMode.BATTERY)
            assertTrue("$q base ${battery.baseQuality}", battery.baseQuality.ordinal >= balanced.baseQuality.ordinal)
            assertTrue("$q cap ${battery.decoderHardCap}", battery.decoderHardCap <= balanced.decoderHardCap)
        }
    }

    @Test fun device_caps_fold_the_reported_ceiling_into_the_hard_cap() {
        fun cap(q: AppSettings.PreviewQuality, reported: Int?) =
            PreviewTuning.from(q, AppSettings.PerformanceMode.BALANCED, PreviewTuning.DeviceCaps(reported)).decoderHardCap
        // one slot of headroom kept for export — DecoderBudget's own rule
        assertEquals(1, cap(AppSettings.PreviewQuality.MEDIUM, 1))
        assertEquals(1, cap(AppSettings.PreviewQuality.MEDIUM, 2))
        assertEquals(2, cap(AppSettings.PreviewQuality.MEDIUM, 3))
        assertEquals(3, cap(AppSettings.PreviewQuality.MEDIUM, 4))
        assertEquals(4, cap(AppSettings.PreviewQuality.MEDIUM, 5))   // the full 4 stays
        assertEquals(4, cap(AppSettings.PreviewQuality.MEDIUM, 32))
        // LOW's reduced cap of 3 can only be folded lower
        assertEquals(2, cap(AppSettings.PreviewQuality.LOW, 3))
        assertEquals(3, cap(AppSettings.PreviewQuality.LOW, 8))
    }

    @Test fun unknown_or_invalid_device_caps_leave_the_table_untouched() {
        for (q in Q) for (m in M) {
            val untouched = PreviewTuning.from(q, m)
            for (bad in listOf(null, 0, -3)) {
                assertEquals("$q+$m caps=$bad", untouched, PreviewTuning.from(q, m, PreviewTuning.DeviceCaps(bad)))
            }
        }
    }

    /**
     * The fold is redundant BY DESIGN: folding the device ceiling into the tuning's hard cap never
     * changes the FINAL budget the controller computes (DecoderBudget stays the single enforcement
     * point).
     */
    @Test fun device_caps_fold_is_redundant_with_decoder_budget_compute() {
        val reported = listOf(null, 1, 2, 3, 4, 8, 32)
        for (q in Q) for (m in M) for (r in reported) {
            val tuning = PreviewTuning.from(q, m, PreviewTuning.DeviceCaps(r))
            // the table's cap BEFORE the device fold (re-derived independently here)
            val unfolded = when {
                m == AppSettings.PerformanceMode.QUALITY -> DecoderBudget.DEFAULT_HARD_CAP
                q == AppSettings.PreviewQuality.LOW || m == AppSettings.PerformanceMode.BATTERY -> 3
                else -> DecoderBudget.DEFAULT_HARD_CAP
            }
            for (qualityCap in 3..6) {
                assertEquals(
                    "$q+$m reported=$r qualityCap=$qualityCap",
                    DecoderBudget.compute(r, qualityCap, unfolded),
                    DecoderBudget.compute(r, qualityCap, tuning.decoderHardCap),
                )
            }
        }
    }

    /** The default settings keep today's FINAL budget bit-identically on every device. */
    @Test fun defaults_keep_todays_final_decoder_budget_on_every_device() {
        val reported = listOf(null, 1, 2, 3, 4, 8, 32)
        for (r in reported) {
            val tuning = PreviewTuning.from(
                AppSettings.PreviewQuality.MEDIUM,
                AppSettings.PerformanceMode.BALANCED,
                PreviewTuning.DeviceCaps(r),
            )
            for (qualityCap in 3..6) {
                assertEquals(
                    "reported=$r qualityCap=$qualityCap",
                    DecoderBudget.compute(r, qualityCap),                          // today's call
                    DecoderBudget.compute(r, qualityCap, tuning.decoderHardCap),
                )
            }
        }
    }

    @Test fun preview_size_follows_the_tuning_long_side_bound() {
        // 1920x1080 canvas: today's bound gives 1280 wide; HIGH gives native.
        assertEquals(1280 to 720, QualityGovernor.previewSize(1920, 1080, QualityGovernor.Quality.FULL, 1280))
        assertEquals(1920 to 1080, QualityGovernor.previewSize(1920, 1080, QualityGovernor.Quality.FULL, 1920))
        // LOW's base MEDIUM halves the render scale regardless of the bound.
        assertEquals(640 to 360, QualityGovernor.previewSize(1280, 720, QualityGovernor.Quality.MEDIUM, 1280))
    }
}

/** QualityGovernor response to a tuning's base quality. */
class TunedGovernorTest {

    @Test fun set_base_quality_lowers_the_current_quality_immediately() {
        val g = QualityGovernor()
        assertEquals(QualityGovernor.Quality.MEDIUM, g.setBaseQuality(QualityGovernor.Quality.MEDIUM))
        assertEquals(QualityGovernor.Quality.MEDIUM, g.quality)
        assertEquals(QualityGovernor.Quality.LOW, g.setBaseQuality(QualityGovernor.Quality.LOW))
        assertEquals(QualityGovernor.Quality.LOW, g.quality)
    }

    @Test fun raising_the_base_leaves_the_climb_to_the_adaptive_upgrade_path() {
        val g = QualityGovernor()
        g.setBaseQuality(QualityGovernor.Quality.MEDIUM)
        assertEquals(QualityGovernor.Quality.MEDIUM, g.setBaseQuality(QualityGovernor.Quality.FULL)) // no jump
        repeat(5) { g.onWindow(30, 0, 5.0, 33.3) }
        assertEquals(QualityGovernor.Quality.MEDIUM, g.quality)   // slow upgrade: 5 good windows is not enough
        repeat(7) { g.onWindow(30, 0, 5.0, 33.3) }               // 12 total: MEDIUM→HIGH (6th) →FULL (12th)
        assertEquals(QualityGovernor.Quality.FULL, g.quality)     // now at the new base
    }

    @Test fun adaptive_steps_never_rise_above_the_base() {
        val g = QualityGovernor()
        g.setBaseQuality(QualityGovernor.Quality.MEDIUM)
        repeat(2) { g.onWindow(30, 10, 20.0, 33.3) }   // overload → LOW
        assertEquals(QualityGovernor.Quality.LOW, g.quality)
        repeat(10) { g.onWindow(30, 0, 5.0, 33.3) }    // plenty of good windows
        assertEquals(QualityGovernor.Quality.MEDIUM, g.quality)  // tops at the base, never FULL
    }

    @Test fun thermal_ceiling_still_wins_over_a_higher_base() {
        val g = QualityGovernor()
        g.setBaseQuality(QualityGovernor.Quality.FULL)
        assertEquals(QualityGovernor.Quality.LOW, g.onThermalStatus(3))
        repeat(30) { g.onWindow(30, 0, 1.0, 33.3) }
        assertEquals(QualityGovernor.Quality.LOW, g.quality)     // thermal blocks upgrades
    }

    @Test fun memory_pressure_and_base_combine_to_the_worse_ceiling() {
        val g = QualityGovernor()
        g.setBaseQuality(QualityGovernor.Quality.HIGH)
        assertEquals(QualityGovernor.Quality.HIGH, g.quality)
        g.onMemoryPressure(true)
        assertEquals(QualityGovernor.Quality.MEDIUM, g.ceiling)  // worse of memory (MEDIUM) and base (HIGH)
        g.onMemoryPressure(false)
        assertEquals(QualityGovernor.Quality.HIGH, g.ceiling)    // base is the binding cap again
    }
}

/** DecoderBudget response to a tuning's hard cap. */
class TunedBudgetTest {

    @Test fun defaults_keep_todays_budget_exactly() {
        val t = PreviewTuning.from(AppSettings.PreviewQuality.MEDIUM, AppSettings.PerformanceMode.BALANCED)
        assertEquals(4, DecoderBudget.compute(32, 6, t.decoderHardCap))
        assertEquals(4, DecoderBudget.compute(null, 6, t.decoderHardCap))
        assertEquals(1, DecoderBudget.compute(2, 6, t.decoderHardCap))
    }

    @Test fun battery_tuning_reduces_the_budget_on_a_big_device() {
        val t = PreviewTuning.from(AppSettings.PreviewQuality.MEDIUM, AppSettings.PerformanceMode.BATTERY)
        assertEquals(3, DecoderBudget.compute(32, 6, t.decoderHardCap))
    }

    @Test fun quality_tuning_keeps_the_full_budget_on_a_big_device() {
        val t = PreviewTuning.from(AppSettings.PreviewQuality.MEDIUM, AppSettings.PerformanceMode.QUALITY)
        assertEquals(4, DecoderBudget.compute(32, 6, t.decoderHardCap))
    }

    @Test fun low_tuning_reduces_the_budget_on_a_big_device() {
        val t = PreviewTuning.from(AppSettings.PreviewQuality.LOW, AppSettings.PerformanceMode.BALANCED)
        assertEquals(3, DecoderBudget.compute(32, 6, t.decoderHardCap))
    }
}
