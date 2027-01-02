package app.clipforge.feature.editor

import android.view.Surface
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.MoveClipCommand
import app.clipforge.core.model.command.TrimClipCommand
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.core.model.timeline.FrameTimeMath
import app.clipforge.media.monitor.ResourceMonitor
import app.clipforge.media.preview.PreviewController
import app.clipforge.media.preview.PreviewState
import app.clipforge.media.preview.core.PreviewTuning
import app.clipforge.media.preview.core.QualityGovernor
import app.clipforge.core.model.rendering.TransientOverride
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** One project with a single 10 s clip of a [fps] source on track t1. */
private fun makeProject(fps: Double): EditorProject {
    val source = VideoSource(
        id = "s1", uri = "content://video/1", displayName = "v",
        durationUs = 10_000_000L, width = 1920, height = 1080, fps = fps,
    )
    val clip = VideoClip(
        id = "c1", trackId = "t1", sourceRef = "s1",
        sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
    )
    return EditorProject(
        metadata = ProjectMetadata("p1", "test", 0L, 0L),
        mediaSources = MediaSources(videos = listOf(source)),
        timeline = Timeline(videoTracks = listOf(VideoTrack(id = "t1", clips = listOf(clip)))),
    )
}

/**
 * The [PreviewController] seam is faked (it is an interface by design), the resource monitor
 * is injected as the pure `resources` probe (5.2 seam) and the polling loop runs on virtual
 * time (kotlinx-coroutines-test).
 */
class PlaybackCoordinatorTest {

    // Fakes.

    private class FakePreview : PreviewController {
        override val state = MutableStateFlow(PreviewState())
        override val positionUs = MutableStateFlow(0L)

        var played = 0; var paused = 0; var released = 0
        val seeks = mutableListOf<Pair<Long, Boolean>>()
        var lastStepFrames = 0
        var scrubbing = -1
        var memoryPressure: Boolean? = null
        var projects = 0

        override fun attachSurface(surface: Surface) {}
        override fun detachSurface() {}
        override fun setProject(project: EditorProject) { projects++ }
        override fun setTransientOverride(override: TransientOverride?) {}
        override fun play() { played++ }
        override fun pause() { paused++ }
        var clearedErrors = 0
        override fun clearError() { clearedErrors++ }
        override fun seekTo(us: Long, precise: Boolean) { seeks.add(us to precise) }
        override fun stepFrames(frames: Int) { lastStepFrames = frames }
        override fun setScrubbing(active: Boolean) { scrubbing = if (active) 1 else 0 }
        override fun onMemoryPressure(pressed: Boolean) { memoryPressure = pressed }
        override fun tuningFor(
            previewQuality: AppSettings.PreviewQuality,
            performanceMode: AppSettings.PerformanceMode,
        ): PreviewTuning = PreviewTuning(QualityGovernor.Quality.FULL, 12, 4, 1280)
        override fun applyTuning(tuning: PreviewTuning) {}
        override fun setEditTimeFrameCap(maxFps: Int?) {}
        override fun diagnostics(): String = ""
        override fun release() { released++ }
    }

    private class Harness(fps: Double = 30.0) {
        val preview = FakePreview()
        val state = MutableStateFlow(UiState(durationUs = 10_000_000L))
        var probeCalls = 0
        var memoryPressure = false
        val edits = mutableListOf<EditingCommand>()
        val project = makeProject(fps)
        var selected: VideoClip? = null
        val scope = TestScope()
        val coordinator = PlaybackCoordinator(
            preview = preview,
            resources = {
                probeCalls++
                app.clipforge.media.api.ResourceSnapshot(
                    thermalStatus = 0, thermalPressure = false,
                    memoryPressure = memoryPressure, availableRamMb = 1024,
                )
            },
            scope = scope,
            state = state,
            inspector = TimelineSelectionInspector(),
            session = TestEditorSession({ project }),
            selection = FakeSelectionAccess(clip = { selected }),
            edits = FakeEditCommands { edits.add(it) },
        )
    }

    // Transport.

    /** seekTo clamps into the timeline extent and forwards the precise flag. */
    @Test
    fun seekClampsToTimelineExtent() {
        val h = Harness()
        h.coordinator.seekTo(15_000_000L)
        assertEquals(10_000_000L to true, h.preview.seeks.last())
        assertEquals(10_000_000L, h.state.value.positionUs)

        h.coordinator.seekTo(-5L)
        assertEquals(0L to true, h.preview.seeks.last())
        assertEquals(0L, h.state.value.positionUs)

        h.coordinator.seekTo(1_234_567L)
        assertEquals(1_234_567L to true, h.preview.seeks.last())
    }

    /**
     * A zero/unknown duration collapses the clamp to 0 (no negative seeks). NOTE: that also
     * drops every seek issued while durationUs is still 0 (during project load) — pinned here
     * as the current contract; revisit if scrubbing during load should work.
     */
    @Test
    fun seekWithUnknownDurationClampsToZero() {
        val h = Harness()
        h.state.value = h.state.value.copy(durationUs = 0L)
        h.coordinator.seekTo(5_000_000L)
        assertEquals(0L to true, h.preview.seeks.last())
    }

    /** Scrubbing flips the seek mode: fast sync-frame seeks while dragging. */
    @Test
    fun scrubbingSwitchesSeekToFastMode() {
        val h = Harness()
        h.coordinator.scrubbing(true)
        assertEquals(1, h.preview.scrubbing)
        h.coordinator.seekTo(2_000_000L)
        assertEquals(2_000_000L to false, h.preview.seeks.last())

        h.coordinator.scrubbing(false)
        assertEquals(0, h.preview.scrubbing)
        h.coordinator.seekTo(2_500_000L)
        assertEquals(2_500_000L to true, h.preview.seeks.last())
    }

    /** togglePlay routes play when idle and pause while playing. */
    @Test
    fun togglePlayRoutesPlayAndPause() {
        val h = Harness()
        h.coordinator.togglePlay()
        assertEquals(1, h.preview.played)
        assertEquals(0, h.preview.paused)

        // The poll loop (started by togglePlay) reads the fake's state and
        // mirrors isPlaying into UiState — flip the fake and advance virtual time.
        h.preview.state.value = h.preview.state.value.copy(isPlaying = true)
        h.scope.testScheduler.runCurrent()
        h.coordinator.togglePlay()
        assertEquals(1, h.preview.paused)
        assertEquals(1, h.preview.played)
    }

    // Frame-rate math (AutoFPS rational rates through FrameTimeMath).

    /** The project's frame rate comes from the dominant source, 30 fallback. */
    @Test
    fun projectFrameRateUsesDominantSource() {
        assertEquals(30 to 1, Harness(30.0).coordinator.projectFrameRate())
        // 29.97 stays the REAL rational rate (30000/1001), not a snapped 30.
        assertEquals(30000 to 1001, Harness(29.97).coordinator.projectFrameRate())
    }

    /** No project at all → the documented 30 fallback. */
    @Test
    fun projectFrameRateFallsBackTo30WithoutProject() {
        val h = Harness()
        val c = PlaybackCoordinator(
            preview = h.preview, resources = { app.clipforge.media.api.ResourceSnapshot(0, false, false, 1024) },
            scope = h.scope, state = h.state, inspector = TimelineSelectionInspector(),
            session = TestEditorSession({ null }),
            selection = FakeSelectionAccess(),
            edits = FakeEditCommands(),
        )
        assertEquals(30 to 1, c.projectFrameRate())
    }

    /** stepFramesPrecise lands exactly on frame starts at the project rate. */
    @Test
    fun stepFramesPreciseLandsOnFrameBoundaries() {
        val h = Harness(30.0)
        h.preview.positionUs.value = 0L
        h.coordinator.stepFramesPrecise(5)
        val expected = FrameTimeMath.frameStartUs(5, 30)
        assertEquals(expected, h.preview.seeks.last().first)
        assertEquals(expected, h.state.value.positionUs)

        // Stepping BACK from a mid-frame position clamps at frame 0, never negative. The
        // playhead now travels through the LIVE flow (seekTo still settles it into UiState).
        h.preview.positionUs.value = 1_000L
        h.coordinator.stepFramesPrecise(-5)
        assertEquals(0L, h.preview.seeks.last().first)
    }

    /** The transport label shows minutes:seconds, the frame index and fps. */
    @Test
    fun positionFrameLabelCarriesFrameAndRate() {
        val h = Harness(30.0)
        h.preview.positionUs.value = 1_000_000L
        assertEquals("0:01 · f30 @ 30 fps", h.coordinator.positionFrameLabel())
    }

    // Frame-level edits: µs deltas = frames × frameDuration(× speed).

    @Test
    fun trimStartByFramesIssuesFrameAlignedTrim() {
        val h = Harness(30.0)
        h.selected = h.project.timeline.videoTracks.single().clips.single()
        h.coordinator.trimStartByFrames(3)
        val expected = (FrameTimeMath.frameDurationUs(30) * 3).toLong()
        val cmd = h.edits.single() as TrimClipCommand
        assertEquals("c1", cmd.clipId)
        assertEquals(expected, cmd.newSourceInUs)
        assertEquals(10_000_000L, cmd.newSourceOutUs)
        // Low #12: the coordinator has no refresh callback at all — EditorViewModel.editCommand
        // alone calls refreshFromSession() after every command (Phase 4 removed the dead seam).
    }

    @Test
    fun trimEndByFramesIssuesFrameAlignedTrim() {
        val h = Harness(30.0)
        h.selected = h.project.timeline.videoTracks.single().clips.single()
        h.coordinator.trimEndByFrames(-2)
        val expected = 10_000_000L - (FrameTimeMath.frameDurationUs(30) * 2)
        val cmd = h.edits.single() as TrimClipCommand
        assertEquals(0L, cmd.newSourceInUs)
        assertEquals(expected, cmd.newSourceOutUs)
    }

    @Test
    fun moveByFramesIssuesFrameAlignedMove() {
        val h = Harness(30.0)
        h.selected = h.project.timeline.videoTracks.single().clips.single()
            .copy(timelineStartUs = 1_000_000L)
        h.coordinator.moveByFrames(-4)
        val expected = (1_000_000L - FrameTimeMath.frameDurationUs(30) * 4).coerceAtLeast(0L)
        val cmd = h.edits.single() as MoveClipCommand
        assertEquals("c1", cmd.clipId)
        assertEquals(expected, cmd.newTimelineStartUs)
    }

    /** No selection → the frame-level edits are inert. */
    @Test
    fun frameEditsWithoutSelectionDoNothing() {
        val h = Harness()
        h.coordinator.trimStartByFrames(1)
        h.coordinator.trimEndByFrames(1)
        h.coordinator.moveByFrames(1)
        assertTrue(h.edits.isEmpty())
    }

    // Polling loop (P0 ANR fix): state-aware writes only.

    /**
     * PLAYBACK RECOMPOSITION SPLIT (Phase 2): position ticks NEVER rewrite UiState — the 20 Hz
     * mirror was the recomposition storm's source. The playhead is served LIVE through
     * [PlaybackCoordinator.currentPositionUs]; UiState.positionUs keeps the last settled value.
     */
    @Test
    fun `position ticks stay out of ui state and are served live`() {
        val h = Harness()
        h.coordinator.ensurePolling()
        h.scope.testScheduler.runCurrent()
        h.preview.positionUs.value = 1_000_000L
        h.scope.testScheduler.advanceTimeBy(1_000L)
        h.scope.testScheduler.runCurrent()
        // The LIVE accessor carries the playhead at render rate…
        assertEquals(1_000_000L, h.coordinator.currentPositionUs())
        // …while UiState stays untouched (zero playback recompositions for the editor tree).
        assertEquals(0L, h.state.value.positionUs)
    }

    /**
     * The ANR fix's core invariant: while NOTHING changes (paused, no edit), the loop must NOT
     * rewrite UiState — zero idle recompositions.
     */
    @Test
    fun idlePollWritesNoStateWhenNothingChanged() {
        val h = Harness()
        h.coordinator.ensurePolling()
        h.scope.testScheduler.runCurrent()      // first write (initial position)
        val before = h.state.value
        // 4 s of idle = 8 polls at the 2 Hz idle cadence, well past one 20-iteration monitor tick's
        // write (so the identity is stable for the whole window, not accidentally between monitor
        // ticks).
        h.scope.testScheduler.advanceTimeBy(4_000L)
        h.scope.testScheduler.runCurrent()
        assertSame(before, h.state.value)
        assertNull(h.state.value.previewError)
    }

    /** The monitor probe feeds preview quality AND the state flags every ~5s. */
    @Test
    fun monitorProbeFeedsPreviewAndStateFlags() {
        val h = Harness()
        h.memoryPressure = true
        h.coordinator.ensurePolling()
        h.scope.testScheduler.runCurrent()      // tick 0 → probe runs immediately
        assertEquals(1, h.probeCalls)
        assertEquals(true, h.preview.memoryPressure)
        assertTrue(h.state.value.memoryPressure)
        h.scope.testScheduler.advanceTimeBy(10_000L)
        h.scope.testScheduler.runCurrent()
        assertTrue(h.probeCalls >= 2)            // ~5s cadence over 10s
    }

    /** release() cancels the collector + monitor and releases the preview once. */
    @Test
    fun releaseCancelsCollectorAndReleasesPreview() {
        val h = Harness()
        h.coordinator.ensurePolling()
        h.scope.testScheduler.runCurrent()
        h.coordinator.release()
        assertEquals(1, h.preview.released)
        // The collector job is dead (position changes no longer propagate)...
        h.preview.positionUs.value = 9_999_999L
        h.scope.testScheduler.runCurrent()
        h.scope.testScheduler.advanceTimeBy(1_000L)
        h.scope.testScheduler.runCurrent()
        assertNotEquals(9_999_999L, h.state.value.positionUs)
        // ...and the caller's scope itself is NOT cancelled anymore (the shared viewModelScope
        // outlives the coordinator).
        assertTrue(h.scope.isActive)
    }

    /** reloadPreview pushes the project; glPreview additionally needs a Surface. */
    @Test
    fun reloadPreviewSetsAspectAndGatesGlPreviewOnSurface() {
        val h = Harness()
        // No surface attached (surfaceCallback.surfaceCreated is the only other path that flips
        // glPreview true) — the preview still gets the project and the canvas aspect is published.
        h.coordinator.reloadPreview()
        assertEquals(1, h.preview.projects)
        assertFalse(h.state.value.glPreview)
        assertEquals(16f / 9f, h.state.value.canvasAspect, 1e-6f)
    }

    // Rate limiting (the ANR cap the reactive rewrite lost): position-driven UiState writes
    // are bounded to ~20 Hz; play/pause/error changes stay IMMEDIATE.

    /** Counts every distinct UiState instance the coordinator ever wrote. */
    private class WriteCounter {
        var writes = 0
        var lastPlaying: Boolean? = null
        var lastPos: Long? = null
        val causes = mutableListOf<String>()
        fun observe(state: UiState) {
            // NULLABLE baselines: the FIRST observation only PRIMES the counter (the
            // initial UiState is not a "write" — the old -1L sentinel counted the
            // pre-existing position 0 as a phantom write on the very first collect).
            val playing = lastPlaying
            val pos = lastPos
            if (playing == null || pos == null) {
                lastPlaying = state.isPlaying; lastPos = state.positionUs
                return
            }
            if (state.isPlaying != playing || state.positionUs != pos) {
                causes += "playing $playing->${state.isPlaying} pos $pos->${state.positionUs}"
                lastPlaying = state.isPlaying; lastPos = state.positionUs; writes++
            }
        }
    }

    /**
     * PLAYBACK RECOMPOSITION SPLIT (Phase 2): 1000 render-tick position updates (60 Hz ≈ 16 s
     * of playback) produce ZERO position-driven UiState writes — not merely a bounded rate.
     * The final playhead still arrives through the live flow.
     */
    @Test
    fun `thousand position ticks produce zero ui state writes`() {
        val h = Harness()
        h.coordinator.ensurePolling()
        h.scope.testScheduler.runCurrent()
        val counter = WriteCounter().also { it.observe(h.state.value) }
        // One subscription tracking every UiState instance swap.
        var lastSeen: UiState? = null
        val job = h.scope.launch {
            h.state.collect { s -> if (s !== lastSeen) { lastSeen = s; counter.observe(s) } }
        }

        // 1000 render ticks, 16.6 ms apart (60 Hz) — each moves the playhead.
        repeat(1000) { i ->
            h.preview.positionUs.value = (i + 1) * 16_600L
            h.scope.testScheduler.advanceTimeBy(16)
            h.scope.testScheduler.runCurrent()
        }
        h.scope.testScheduler.advanceTimeBy(200)    // let the last sample window close
        h.scope.testScheduler.runCurrent()
        job.cancel()

        // The playhead DID reach the end (served live, never dropped)…
        assertEquals(1000 * 16_600L, h.coordinator.currentPositionUs())
        // …but the editor tree was never recomposed for a single tick.
        assertEquals(
            "position ticks must not write UiState (got ${counter.writes} writes for 1000 ticks: ${counter.causes})",
            0,
            counter.writes,
        )
    }

    /** Play/pause changes are NOT sampled: they land in UiState immediately. */
    @Test
    fun `play and pause land immediately despite the position sampler`() {
        val h = Harness()
        h.coordinator.ensurePolling()
        h.scope.testScheduler.runCurrent()

        // Position ticks are pending mid-sample-window when play arrives…
        h.preview.positionUs.value = 1_000_000L
        h.scope.testScheduler.runCurrent()
        h.preview.state.value = h.preview.state.value.copy(isPlaying = true)
        h.scope.testScheduler.runCurrent()
        // …and the playing flag is visible WITHOUT waiting out a 50 ms sample period.
        assertTrue(h.state.value.isPlaying)

        // Same immediacy for pause.
        h.preview.state.value = h.preview.state.value.copy(isPlaying = false)
        h.scope.testScheduler.runCurrent()
        assertFalse(h.state.value.isPlaying)
    }
}
