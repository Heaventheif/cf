package app.clipforge.feature.editor

import android.view.Surface
import android.view.SurfaceHolder
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.timeline.FrameTimeMath
import app.clipforge.media.api.PreviewSession
import app.clipforge.media.api.ResourceSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * PlaybackCoordinator: the PreviewController lifecycle extracted from
 * EditorViewModel — the SurfaceHolder callback, the single polling loop, the ResourceMonitor
 * feed and the playback transport (play/seek/step/ scrubbing + frame-rate math and frame-level
 * edits).
 */
class PlaybackCoordinator(
    private val preview: PreviewSession,
    private val resources: () -> ResourceSnapshot,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UiState>,
    private val inspector: TimelineSelectionInspector,
    private val session: EditorSessionAccess,
    private val selection: EditorSelectionAccess,
    private val edits: EditorEditCommands,
) : EditorPlaybackAccess {

    private var surface: Surface? = null

    /** True while the finger drags the playhead (selects fast scrub seeks vs exact seeks). */
    private var scrubbingActive = false

    // Single collector, tied to the ViewModel scope (cancelled in release). Started once —
    // the preview's StateFlows push every actual change; no sampling loop.
    private var pollJob: Job? = null

    /** The independent resource-monitor ticker (probe now, then every ~5 s). */
    private var monitorJob: Job? = null

    val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            surface = holder.surface
            preview.attachSurface(holder.surface)
            reloadPreview()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            // Blocks (bounded) until the render thread has stopped using the Surface; the controller
            // itself (project, clock, position) survives, so re-attaching resumes where it was.
            preview.detachSurface()
            state.update { it.copy(glPreview = false) }
            surface = null
        }
    }

    /** Pushes the live project to the preview. */
    override fun reloadPreview() {
        val project = session.currentProject() ?: return
        preview.setProject(project)
        state.update { it.copy(
            // Text-only projects also render through GL so on-canvas text handles work.
            glPreview = surface != null && (inspector.hasVideo(project) || inspector.hasTextContent(project)),
            canvasAspect = if (project.canvas.height > 0)
                project.canvas.width.toFloat() / project.canvas.height else 16f / 9f,
        ) }
    }

    /** Plain-text preview snapshot for bug reports. */
    fun previewDiagnostics(): String = preview.diagnostics()

    /**
     * LIVE playhead (µs) — conflated, render-rate. The draw phase (TimelineView playhead Canvas,
     * trim-handle snapping) and edit-at-playhead logic read this; UiState.positionUs is only a
     * settled snapshot (seek / pause / load), so playback no longer recomposes the UI tree per
     * 20 Hz tick.
     */
    override fun currentPositionUs(): Long = preview.positionUs.value

    /** The LIVE playhead as an observable flow (conflated, render-rate) — draw-phase reads only. */
    val livePositionUs: kotlinx.coroutines.flow.StateFlow<Long> get() = preview.positionUs

    override fun ensurePolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            // REACTIVE (replaced the while(true) poll): the preview ALREADY exposes its state
            // and position as StateFlows — collect them instead of sampling. One emission per
            // actual change; the write guard below keeps the "zero idle recompositions" ANR
            // invariant (only a CHANGED position/playing/error/capped value rewrites UiState).
            // On mid-tier devices the main thread accumulated >10 s inside Compose draws and
            // input dispatch timed out (the reported ANR) — the state-aware write is what fixed
            // it, and it survives the reactive rewrite unchanged.
            var lastPlaying = false
            var lastError: String? = null
            // One allocation-free check replaces an activeTextsAt() scan per emission — a
            // project with NO text/subtitle tracks (the common case) can never produce captions,
            // so the Main-thread list allocation is skipped entirely.
            var hasTextTracks = false
            // Long.MIN_VALUE, NOT -1: with -1, a first emission at pos == 0 computed
            // 0 / QUANT == -1 / QUANT (both 0) and SKIPPED the caption lookup at the very
            // start of the timeline — cues covering t=0 never showed until the playhead moved.
            var lastTextsAt = Long.MIN_VALUE
            // REACTIVE (replaced the while(true) poll): the preview ALREADY exposes its state
            // and position as StateFlows — collect them instead of sampling. One emission per
            // actual change.
            //
            // PLAYBACK RECOMPOSITION SPLIT: positionUs is NO LONGER mirrored into UiState per
            // tick. Every 20 Hz position write recomposed EditorScreen → TimelineView →
            // sharedSnapTargets rebuild → every TimelineClip (the recomposition storm). The
            // playhead now travels through [currentPositionUs] (draw-phase reads) while
            // UiState.positionUs keeps the last SETTLED position (seek / pause edge / load).
            // Transport state (play/pause), errors, capping, caption lists and the keyframed
            // selection transform STILL land in UiState — but only when they actually change.
            val sampledPosition = preview.positionUs
                .sample(POSITION_SAMPLE_MS)
                .onStart { emit(preview.positionUs.value) }
            combine(preview.state, sampledPosition) { ps, pos -> ps to pos }
                .collect { (ps, pos) ->
                    val playing = ps.isPlaying || ps.isStarting
                    val project = session.currentProject()
                    // Recompute every emission: the latch used to flip only false → true, so a
                    // project switch from text to no-text kept the caption scan enabled (low #12).
                    hasTextTracks = project != null &&
                        (project.timeline.textTracks.isNotEmpty() || project.timeline.subtitleTracks.isNotEmpty())
                    // Caption re-scan only when text/subtitle tracks exist AND the playhead
                    // crossed a quantized 100 ms caption boundary (SRT/VTT cues are never denser).
                    val activeTexts = if (hasTextTracks && pos / CAPTION_QUANT_US != lastTextsAt / CAPTION_QUANT_US) {
                        inspector.activeTextsAt(project, pos)
                    } else {
                        state.value.activeTexts
                    }
                    lastTextsAt = pos
                    val perf = if (playing) ps.perf else null
                    state.update { st ->
                        if (playing != st.isPlaying || ps.error != lastError ||
                            ps.audioCappedCount != st.previewAudioCappedCount ||
                            perf != st.previewPerf ||
                            activeTexts != st.activeTexts
                        ) {
                            lastError = ps.error
                            st.copy(
                                // "Starting" counts as playing for the button: the user pressed play, show pause.
                                isPlaying = playing,
                                activeTexts = activeTexts,
                                previewError = ps.error,
                                previewPerf = perf,
                                previewAudioCappedCount = ps.audioCappedCount,
                                missingMedia = ps.missingSources.isNotEmpty(),
                            )
                        } else {
                            st
                        }
                    }
                    // Playback just stopped: mirror the settled playhead ONCE so the
                    // UiState snapshot (panels, add-at-playhead defaults, next Play) is fresh.
                    // The LIVE position, not the sampled one — `pos` lags up to one
                    // POSITION_SAMPLE_MS tick and parked the playhead slightly back.
                    if (lastPlaying && !playing) {
                        val settledPos = preview.positionUs.value
                        state.update { st ->
                            if (st.positionUs != settledPos) {
                                withTransformUi(
                                    st.copy(positionUs = settledPos),
                                    project, st.selectedClipId, settledPos,
                                )
                            } else {
                                st
                            }
                        }
                    }
                    lastPlaying = playing
                    // While playing, the selected clip's keyframed transform must follow the playhead — but ONLY
                    // when a keyframed clip is actually under it, and only when the sampled value CHANGED (compare
                    // first, then write, so a static selection allocates nothing per tick).
                    val selId = state.value.selectedClipId
                    if (selId != null) {
                        val selClip = project?.let { inspector.findClip(it, selId) }
                        // Video / still clips and PiP images carry transform keyframes (ClipKeyframes).
                        val keyframed =
                            app.clipforge.core.model.animation.ClipKeyframes.of(selClip).isNotEmpty()
                        val withinExtent = selClip != null &&
                            pos >= selClip.timelineStartUs &&
                            pos < selClip.timelineStartUs + selClip.durationOnTimelineUs
                        if (keyframed && withinExtent) {
                            val sampled = inspector.transformUiFor(project, selId, pos)
                            if (!transformUiEquals(state.value.selectedTransformUi, sampled)) {
                                state.update { it.copy(selectedTransformUi = sampled) }
                            }
                        }
                    }
                }
        }
        // Resource monitoring: refresh memory/thermal every ~5s (probe once immediately) and
        // feed the preview's quality governor (thermal is also observed directly by the
        // controller). A dedicated ticker — independent of the state flow above.
        if (monitorJob?.isActive != true) {
            monitorJob = scope.launch {
                while (true) {
                    val res = resources()
                    preview.onMemoryPressure(res.memoryPressure)
                    state.update { it.copy(
                        memoryPressure = res.memoryPressure,
                        thermalPressure = res.thermalPressure,
                    ) }
                    delay(MONITOR_INTERVAL_MS)
                }
            }
        }
    }

    fun togglePlay() {
        if (state.value.isPlaying) preview.pause() else preview.play()
        ensurePolling()
    }

    /** Seeks the playhead (timeline scrub / tap) — video AND audio share one clock in the controller. */
    override fun seekTo(positionUs: Long) {
        val dur = state.value.durationUs
        val pos = positionUs.coerceIn(0L, if (dur > 0) dur else 0L)
        preview.seekTo(pos, precise = !scrubbingActive)
        // Scrubbing across keyframes re-samples the selected clip's transform — the PiP handles follow
        // the playhead instead of freezing.
        state.update { st ->
            withTransformUi(
                st.copy(
                    positionUs = pos,
                    activeTexts = inspector.activeTextsAt(session.currentProject(), pos),
                ),
                session.currentProject(), st.selectedClipId, pos,
            )
        }
    }

    /** Exact frame stepping at the project's real frame rate (pauses first). */
    fun stepFrames(frames: Int) {
        preview.stepFrames(frames)
    }

    fun scrubbing(active: Boolean) {
        scrubbingActive = active
        preview.setScrubbing(active)
    }

    // Frame-level editing: one-frame trim / move at the ACTIVE project frame rate —
    // zoom-independent (commands operate on µs, the timeline scale is a pure view transform).

    /** The active project's rational frame rate (dominant source, 30 fallback). */
    fun projectFrameRate(): Pair<Int, Int> {
        val project = session.currentProject() ?: return 30 to 1
        // The decision is already the exact rational rate — reuse it directly instead of converting to
        // Double and re-rationalizing.
        val fps = app.clipforge.core.model.export.AutoFPS.resolve(project).fps
        return fps.num to fps.den
    }

    override fun frameDurationUs(): Long {
        val (num, den) = projectFrameRate()
        return FrameTimeMath.frameDurationUs(num, den)
    }

    /** Trim the selected clip's START by [frames] frames (positive = later in-point). */
    fun trimStartByFrames(frames: Int) {
        val sel = selection.selectedClip() ?: return
        val d = (frameDurationUs() * frames * sel.effectiveSpeed.coerceAtLeast(0.01)).toLong()
        val newIn = (sel.sourceInUs + d).coerceAtLeast(0L)
        if (newIn >= sel.sourceOutUs) return
        edits.edit(app.clipforge.core.model.command.TrimClipCommand(sel.id, newIn, sel.sourceOutUs))
    }

    /** Trim the selected clip's END by [frames] frames (positive = later out-point). */
    fun trimEndByFrames(frames: Int) {
        val sel = selection.selectedClip() ?: return
        val d = (frameDurationUs() * frames * sel.effectiveSpeed.coerceAtLeast(0.01)).toLong()
        val newOut = sel.sourceOutUs + d
        if (newOut <= sel.sourceInUs) return
        edits.edit(app.clipforge.core.model.command.TrimClipCommand(sel.id, sel.sourceInUs, newOut))
    }

    /** Move the selected clip left/right by [frames] frames on the timeline. */
    fun moveByFrames(frames: Int) {
        val sel = selection.selectedClip() ?: return
        val d = frameDurationUs() * frames
        val newStart = (sel.timelineStartUs + d).coerceAtLeast(0L)
        edits.edit(app.clipforge.core.model.command.MoveClipCommand(sel.id, newStart))
    }

    /** Previous/Next frame with an optional 10-frame step. */
    fun stepFramesPrecise(frames: Int) {
        val (num, den) = projectFrameRate()
        val pos = currentPositionUs()
        val idx = FrameTimeMath.frameIndexAt(pos, num, den)
        val target = FrameTimeMath
            .frameStartUs((idx + frames).coerceAtLeast(0L), num, den)
        seekTo(target)
    }

    /** Current position as "mm:ss.f (frame n @ fps)" for the transport display. */
    fun positionFrameLabel(): String {
        val (num, den) = projectFrameRate()
        val fpsLabel = if (den == 1) "$num" else app.clipforge.core.ui.theme.TimecodeFormat.decimal(num.toDouble() / den, 3)
        val pos = currentPositionUs()
        val idx = FrameTimeMath.frameIndexAt(pos, num, den)
        val seconds = pos / 1_000_000.0
        val mm = (seconds / 60).toInt()
        val ss = (seconds % 60).toInt()
        return String.format(java.util.Locale.ROOT, "%d:%02d · f%d @ %s fps", mm, ss, idx, fpsLabel)
    }

    /**
     * Cancels the collector + monitor ticker BEFORE releasing the player. The caller's scope
     * is no longer cancelled here (it is the shared viewModelScope since the manual-scope
     * removal) — only this coordinator's own jobs.
     */
    fun release() {
        pollJob?.cancel()
        monitorJob?.cancel()
        preview.release()
    }

    /**
     * Stamps the freshly computed selected transform into [state] — the single choke point every
     * selection/position update goes through.
     */
    private fun withTransformUi(
        state: UiState,
        project: EditorProject?,
        selectedId: String?,
        positionUs: Long,
    ): UiState = state.copy(
        selectedTransformUi = inspector.transformUiFor(project, selectedId, positionUs),
    )

    private companion object {
        /** Caption re-scan granularity (µs): SRT/VTT cues are never denser than 100 ms. */
        const val CAPTION_QUANT_US = 100_000L

        /**
         * Position-flow sample period (ms) ≈ the old poll loop's 20 Hz cap — the ANR fix the
         * reactive rewrite lost (positionUs ticks at render rate, ~60 Hz).
         */
        const val POSITION_SAMPLE_MS = 50L

        /** Resource-monitor probe cadence (ms) — matches the old 20-tick × 250 ms average. */
        const val MONITOR_INTERVAL_MS = 5_000L
    }
}
