package app.clipforge.media.preview.core

import app.clipforge.media.preview.core.TransportMachine.Effect
import app.clipforge.media.preview.core.TransportMachine.Event
import app.clipforge.media.preview.core.TransportMachine.State
import org.junit.Assert.*
import org.junit.Test

class FramePacerTest {
    private val period60 = 16_666_667L
    @Test fun frame_math_ntsc() {
        val p = FramePacer(30000, 1001)
        assertEquals(0L, p.frameIndexAt(33_000)); assertEquals(1L, p.frameIndexAt(33_367))
        assertEquals(33_367L, p.frameStartUs(1))
    }
    @Test fun thirty_fps_on_sixty_hz_renders_every_second_vsync() {
        val t = ManualTimeSource(); val clock = MasterClock(t); val p = FramePacer(30)
        clock.seek(0); clock.play()
        var renders = 0; var drops = 0
        repeat(120) { t.advanceNanos(period60)
            val d = p.onVsync(t.nanos(), period60, clock)
            if (d.action == FramePacer.Action.RENDER) { renders++; drops += d.dropped } }
        assertTrue("renders=$renders", renders in 59..61); assertEquals(0, drops)
    }
    @Test fun twentyfour_on_sixty_never_counts_natural_gaps_as_drops_and_covers_all_frames() {
        val t = ManualTimeSource(); val clock = MasterClock(t); val p = FramePacer(24)
        clock.play(); val seen = ArrayList<Long>(); var drops = 0
        repeat(180) { t.advanceNanos(period60); val d = p.onVsync(t.nanos(), period60, clock)
            if (d.action == FramePacer.Action.RENDER) { seen += d.frameIndex; drops += d.dropped } }
        assertEquals(0, drops)
        for (i in 1 until seen.size) assertEquals(1L, seen[i] - seen[i - 1])
    }
    @Test fun late_wakeup_counts_dropped_frames() {
        val t = ManualTimeSource(); val clock = MasterClock(t); val p = FramePacer(60)
        clock.play()
        t.advanceNanos(period60); p.onVsync(t.nanos(), period60, clock)
        t.advanceNanos(period60 * 4)                              // render thread stalled 4 vsyncs
        val d = p.onVsync(t.nanos(), period60, clock)
        assertTrue("dropped=${d.dropped}", d.dropped in 2..4)
    }
    @Test fun frame_rates_map_ntsc_and_integers() {
        assertEquals(30000 to 1001, app.clipforge.core.model.timeline.FrameTimeMath.rational(29.97)); assertEquals(24000 to 1001, app.clipforge.core.model.timeline.FrameTimeMath.rational(23.976))
        assertEquals(25 to 1, app.clipforge.core.model.timeline.FrameTimeMath.rational(25.0)); assertEquals(60 to 1, app.clipforge.core.model.timeline.FrameTimeMath.rational(60.0))
        assertEquals(30 to 1, app.clipforge.core.model.timeline.FrameTimeMath.rational(Double.NaN))
    }
    @Test fun onPresent_uses_exact_presentation_time() {
        val t = ManualTimeSource(); val clock = MasterClock(t); val p = FramePacer(30); clock.play()
        val d = p.onPresent(t.nanos() + 100_000_000L, period60, clock)   // 100 ms ahead → frame 3
        assertEquals(3L, d.frameIndex)
    }
    @Test fun reset_forces_render_of_same_index() {
        val p = FramePacer(30)
        assertEquals(FramePacer.Action.RENDER, p.decide(0, 0, period60).action)
        assertEquals(FramePacer.Action.SKIP, p.decide(1000, 0, period60).action)
        p.reset(); assertEquals(FramePacer.Action.RENDER, p.decide(1000, 0, period60).action)
    }
    @Test fun seek_backwards_is_not_a_drop() {
        val p = FramePacer(30); p.decide(5_000_000, 0, period60)
        assertEquals(0, p.decide(1_000_000, 0, period60).dropped)
    }
}

class QualityGovernorTest {
    @Test fun downgrades_after_two_bad_windows_only() {
        val g = QualityGovernor()
        g.onWindow(30, 10, 20.0, 33.3); assertEquals(QualityGovernor.Quality.FULL, g.quality)
        g.onWindow(30, 10, 20.0, 33.3); assertEquals(QualityGovernor.Quality.HIGH, g.quality)
    }
    @Test fun upgrades_slowly_and_not_while_scrubbing() {
        val g = QualityGovernor(); repeat(4) { g.onWindow(30, 10, 30.0, 33.3) }
        val low = g.quality; assertTrue(low.ordinal >= 2)
        g.setScrubbing(true); repeat(10) { g.onWindow(30, 0, 5.0, 33.3) }; assertEquals(low, g.quality)
        g.setScrubbing(false); repeat(5) { g.onWindow(30, 0, 5.0, 33.3) }; assertEquals(low, g.quality)
        g.onWindow(30, 0, 5.0, 33.3); assertEquals(low.ordinal - 1, g.quality.ordinal)
    }
    @Test fun thermal_forces_ceiling_and_blocks_upgrade() {
        val g = QualityGovernor(); g.onThermalStatus(3)
        assertEquals(QualityGovernor.Quality.LOW, g.quality)
        repeat(30) { g.onWindow(30, 0, 1.0, 33.3) }; assertEquals(QualityGovernor.Quality.LOW, g.quality)
        g.onThermalStatus(0); repeat(6) { g.onWindow(30, 0, 1.0, 33.3) }
        assertEquals(QualityGovernor.Quality.MEDIUM, g.quality)
    }
    @Test fun preview_size_even_and_bounded() {
        val (w, h) = QualityGovernor.previewSize(1920, 1080, QualityGovernor.Quality.MEDIUM)
        assertEquals(0, w % 2); assertEquals(0, h % 2); assertTrue(w <= 1280 * 0.5 + 2)
        val (pw, ph) = QualityGovernor.previewSize(1080, 1920, QualityGovernor.Quality.FULL)
        assertTrue(ph <= 1280 && pw < ph)
    }
}

class TransportMachineTest {
    private val dur = 10_000_000L
    private fun r(s: State, e: Event, live: Long = s.posUs) = TransportMachine.reduce(s, e, dur, live)

    @Test fun play_waits_for_first_frame_before_starting_clock() {
        val a = r(State.Paused(1_000_000), Event.Play)
        assertTrue(a.state is State.Starting); assertTrue(Effect.ClockPlay !in a.effects)
        val b = r(a.state, Event.FirstFrameReady)
        assertTrue(b.state is State.Playing); assertTrue(Effect.ClockPlay in b.effects && Effect.AudioPlay in b.effects)
    }
    @Test fun start_timeout_still_starts() = assertTrue(r(State.Starting(0), Event.StartTimeout).state is State.Playing)
    @Test fun pause_uses_live_clock_position() {
        val o = r(State.Playing(0), Event.Pause, live = 2_345_000)
        assertEquals(State.Paused(2_345_000), o.state)
    }
    @Test fun seek_while_playing_resumes_after_landing() {
        val s = r(State.Playing(0), Event.Seek(4_000_000, false), live = 500_000)
        assertEquals(State.Seeking(4_000_000, resume = true, exact = false), s.state)
        assertTrue(Effect.FlushPipelines(false) in s.effects && Effect.ClockSeek(4_000_000) in s.effects)
        assertTrue(r(s.state, Event.SeekLanded).state is State.Starting)
    }
    @Test fun scrub_while_paused_stays_paused_and_renders() {
        val s = r(State.Paused(0), Event.Seek(1_000_000, false)).state
        val o = r(s, Event.SeekLanded); assertEquals(State.Paused(1_000_000), o.state); assertTrue(Effect.RenderOnce in o.effects)
    }
    @Test fun seek_is_clamped() = assertEquals(dur, r(State.Paused(0), Event.Seek(99_000_000, true)).state.posUs)
    @Test fun play_during_seek_sets_resume_and_pause_clears_it() {
        val s = State.Seeking(1, resume = false, exact = true)
        assertEquals(true, (r(s, Event.Play).state as State.Seeking).resume)
        assertEquals(false, (r(State.Seeking(1, true, true), Event.Pause).state as State.Seeking).resume)
    }
    @Test fun play_at_end_restarts_from_zero() {
        val o = r(State.Ended(dur), Event.Play)
        assertEquals(State.Starting(0), o.state); assertTrue(Effect.ClockSeek(0) in o.effects)
    }
    @Test fun end_reached_only_from_playing() {
        assertTrue(r(State.Playing(0), Event.ReachedEnd).state is State.Ended)
        assertTrue(r(State.Paused(5), Event.ReachedEnd).state is State.Paused)
    }
    @Test fun surface_lost_pauses_playback() = assertTrue(r(State.Playing(0), Event.SurfaceLost, 77).state == State.Paused(77))
    @Test fun released_is_terminal() = assertTrue(r(State.Released(), Event.Play).state is State.Released)
    @Test fun fatal_then_seek_does_not_resurrect() = assertTrue(r(State.Failed(0, "x"), Event.Seek(5, true)).state is State.Failed)
    @Test fun double_play_is_idempotent() = assertTrue(r(State.Playing(0), Event.Play).state is State.Playing)
}
