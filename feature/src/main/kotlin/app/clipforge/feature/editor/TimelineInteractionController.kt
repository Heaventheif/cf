package app.clipforge.feature.editor

import app.clipforge.core.model.command.CloseGapCommand
import app.clipforge.core.model.command.DuplicateClipCommand
import app.clipforge.core.model.command.FreezeFrameCommand
import app.clipforge.core.model.command.MoveClipCommand
import app.clipforge.core.model.command.RemoveClipCommand
import app.clipforge.core.model.command.RippleDeleteClipCommand
import app.clipforge.core.model.command.TrimClipCommand
import app.clipforge.core.model.command.allTracks
import app.clipforge.core.model.command.findTrack
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.VideoClip
import app.clipforge.feature.R
import app.clipforge.media.api.ClipSpec
import app.clipforge.media.api.FrameExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * TimelineInteractionController: the timeline gesture/edit surface extracted from
 * EditorViewModel — split / freeze-frame / delete / move / slip / slide / cross-track move /
 * duplicate / close-gap, the trim tool (relative window + delta + to-playhead) and the
 * canvas-point hit test. Mutations go through the ONE gated edit path ([edits]);
 * reads go through the live session project. The public method names + signatures match the
 * ViewModel façade that previously owned them, so the UI call sites are unchanged.
 */
class TimelineInteractionController(
    private val session: EditorSessionAccess,
    private val env: EditorContext,
    private val freezeFrame: FrameExtractor,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UiState>,
    private val inspector: TimelineSelectionInspector,
    private val edits: EditorEditCommands,
    private val selection: EditorSelectionAccess,
    private val playback: EditorPlaybackAccess,
) {

    /** The clip the trim tool edits: the selected one, else the first video clip. */
    private fun trimTargetClip(): Clip? =
        selection.selectedClip() ?: session.currentProject()?.timeline?.videoTracks?.firstOrNull()?.clips?.firstOrNull()

    /** Splits the selected clip at the playhead (timeline position). */
    fun splitAtPlayhead() {
        val project = session.currentProject() ?: return
        val pos = playback.currentPositionUs()
        val target = selection.selectedClip() ?: clipUnderPlayhead(project, pos)
        if (target == null) {
            edits.showError(env.string(R.string.error_split_needs_clip))
            return
        }
        if (!isCutInsideClip(target, pos, MIN_SPLIT_US)) {
            edits.showError(env.string(R.string.error_split_inside_clip))
            return
        }
        val split = app.clipforge.core.model.command.SplitClipCommand(target.id, pos)
        edits.edit(split)
        // Keep the right half selected so the next tool acts on what follows the cut. The id
        // comes from the COMMAND — re-deriving "${target.id}~$pos" breaks the moment a
        // collision suffix was appended (a re-split at the same timestamp).
        selection.selectClip(split.rightClipId() ?: target.id)
    }

    /**
     * FREEZE FRAME — one tap: extracts the EXACT frame the preview shows at the playhead of a
     * video clip, saves it as a JPEG under imported/<projectId>/ (app-owned, deleted with the
     * project) and applies ONE undoable [FreezeFrameCommand] — split at the playhead + 2 s frozen
     * still inserted between the halves (later clips ripple right; see the command's documented
     * placement policy).
     */
    fun freezeFrameAtPlayhead() {
        val project = session.currentProject() ?: return
        val pos = playback.currentPositionUs()
        // The selected clip wins only when the playhead is inside it; otherwise a clip
        // selected elsewhere on the timeline blocked freezing the clip under the playhead
        // (the panel enables Freeze for any video clip under the playhead). The fallback
        // scans ALL video tracks, not only the first one (PiP video clips live on Video 2).
        fun VideoClip.containsPlayhead() = pos >= timelineStartUs && pos < timelineStartUs + durationOnTimelineUs
        val videoSourceIds = project.mediaSources.videos.mapTo(HashSet()) { it.id }
        val target = (selection.selectedClip() as? VideoClip)?.takeIf { it.containsPlayhead() }
            ?: project.timeline.videoTracks.asSequence()
                .flatMap { it.clips.asSequence() }
                .firstOrNull { it.sourceRef in videoSourceIds && it.containsPlayhead() }
        if (target == null) {
            edits.showError(env.string(R.string.error_freeze_needs_video))
            return
        }
        val start = target.timelineStartUs
        val end = start + target.durationOnTimelineUs
        if (!isCutInsideClip(target, pos, MIN_SPLIT_US)) {
            edits.showError(env.string(R.string.error_split_inside_clip))
            return
        }
        // Only a real VIDEO source can be frame-decoded (an image "still" clip
        // on a video track is already frozen by definition).
        val source = project.mediaSources.videos.firstOrNull { it.id == target.sourceRef }
        if (source == null) {
            edits.showError(env.string(R.string.error_freeze_needs_video))
            return
        }
        val track = project.timeline.findTrack(target.trackId)
        if (track != null && app.clipforge.core.model.command.TrackLockGate.trackBlocksClipEdits(track)) {
            edits.showError(env.string(R.string.error_track_locked))
            return
        }

        val pid = project.metadata.projectId
        val stamp = System.nanoTime()
        // Same preview ClipSpec the preview controller builds — sourceUsAt() is THE timeline→source
        // mapping (speed + trim aware), so the extracted frame is the frame the preview shows at the
        // playhead.
        val spec = ClipSpec(
            id = target.id,
            mediaKey = source.uri,
            trackIndex = 0,
            startUs = start,
            endUs = end,
            sourceInUs = target.sourceInUs,
            sourceOutUs = target.sourceOutUs,
            speed = target.speed,
        )
        val outFile = java.io.File(env.importedMediaDir(pid), "freeze-$stamp.jpg")
        val maxSide = maxOf(project.canvas.width, project.canvas.height)
        val imageId = "img-freeze-${pid.take(8)}-$stamp"
        val label = env.string(R.string.freeze_frame) + " %.1fs".format(pos / 1_000_000.0)
        scope.launch {
            state.update { it.copy(importing = true, errorMessage = null) }
            // try/finally: a THROWN extraction (codec/IO error — not the null return) must
            // not strand importing=true and permanently disable the import UI.
            try {
                val image = freezeFrame
                    .extractToJpeg(spec, pos, source.rotationDegrees, maxSide, imageId, label, outFile)
                // Re-check the world AFTER the (slow, IO) extraction: the clip may be gone or its
                // track locked by now. The JPEG must not survive as an orphan — the project would
                // never reference it, yet it would sit in imported/<pid>/ until project deletion.
                val nowProject = session.currentProject()
                val nowClip = nowProject?.timeline?.videoTracks?.flatMap { it.clips }
                    ?.firstOrNull { it.id == target.id }
                val stillValid = nowProject?.let { p ->
                    val t = nowClip
                    // Null-safe: a clip whose track was DELETED mid-extraction must read as
                    // "not valid", not NPE the coroutine (the old findTrack(t.trackId)!! did).
                    val track = t?.let { p.timeline.findTrack(it.trackId) }
                    t != null && track != null &&
                        !app.clipforge.core.model.command.TrackLockGate.trackBlocksClipEdits(track)
                } ?: false
                if (image == null || !stillValid) {
                    if (image != null) {
                        // The decode DID produce the file — remove it: the command will not run.
                        runCatching { outFile.delete() }
                    }
                    state.update { it.copy(
                        errorMessage = env.string(
                            when {
                                image == null -> R.string.error_freeze_decode
                                nowClip == null -> R.string.error_freeze_clip_removed
                                else -> R.string.error_track_locked
                            },
                        ),
                    ) }
                    return@launch
                }
                val cmd = FreezeFrameCommand(target.id, pos, image)
                edits.edit(cmd)
                // Keep the frozen still selected so the next tool (trim/move) acts on it.
                cmd.addedImageClipId()?.let { selection.selectClip(it) }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                // M30: a cancelled extraction must not leave an orphan JPEG behind.
                runCatching { outFile.delete() }
                throw ce
            } finally {
                state.update { it.copy(importing = false) }
            }
        }
    }

    /** Deletes the selected clip (gap preserved). */
    fun deleteSelectedClip() {
        val sel = selection.selectedClip() ?: return
        edits.edit(RemoveClipCommand(sel.id))
    }

    /** Ripple delete: removes the clip and closes the gap. */
    fun rippleDeleteSelectedClip() {
        val sel = selection.selectedClip() ?: return
        edits.edit(RippleDeleteClipCommand(sel.id))
    }

    /** Moves the selected clip in time (drag from timeline). */
    fun moveClip(clipId: String, newStartUs: Long) {
        edits.edit(MoveClipCommand(clipId, newStartUs.coerceAtLeast(0L)))
    }

    /**
     * SLIP: shifts the selected clip's source window by [deltaUs] — the clip stays put on the
     * timeline but shows earlier/later frames.
     */
    fun slipSelectedClip(deltaUs: Long) {
        val sel = selection.selectedClip() ?: return
        edits.edit(app.clipforge.core.model.command.SlipClipCommand(sel.id, deltaUs))
    }

    /** SLIP by whole frames: speed-aware like every trim. */
    fun slipSelectedClipByFrames(frames: Int) {
        val sel = selection.selectedClip() ?: return
        val d = (playback.frameDurationUs() * frames * sel.effectiveSpeed.coerceAtLeast(0.01)).toLong()
        if (d != 0L) edits.edit(app.clipforge.core.model.command.SlipClipCommand(sel.id, d))
    }

    /** SLIDE by whole frames. */
    fun slideSelectedClipByFrames(frames: Int) {
        val sel = selection.selectedClip() ?: return
        val d = (playback.frameDurationUs() * frames).toLong()
        if (d != 0L) edits.edit(app.clipforge.core.model.command.SlideClipCommand(sel.id, d))
    }

    /** SLIDE: moves the selected clip in time, clamped between its neighbours. */
    fun slideSelectedClip(deltaUs: Long) {
        val sel = selection.selectedClip() ?: return
        edits.edit(app.clipforge.core.model.command.SlideClipCommand(sel.id, deltaUs))
    }

    /**
     * Moves a clip to another compatible track (video→video, audio→audio, overlay→overlay,
     * text↔subtitle).
     */
    fun moveClipToTrack(clipId: String, targetTrackId: String) {
        val project = session.currentProject() ?: return
        val target = project.timeline.findTrack(targetTrackId) ?: return
        if (app.clipforge.core.model.command.TrackLockGate.trackBlocksClipEdits(target)) {
            edits.showError(env.string(R.string.error_track_locked))
            return
        }
        edits.edit(app.clipforge.core.model.command.MoveClipToTrackCommand(clipId, targetTrackId))
    }

    /**
     * DUPLICATE CLIP: copies the selected clip — effects, keyframes, transform, everything — right
     * after the original (or the next free spot on its track).
     */
    fun duplicateSelectedClip() {
        val sel = selection.selectedClip() ?: return
        val cmd = DuplicateClipCommand(sel.id)
        edits.edit(cmd)
        cmd.duplicatedClipId()?.let { selection.selectClip(it) }
    }

    /**
     * CLOSE GAP: ripple-removes the empty gap BEFORE the selected clip on its track; when nothing
     * is selected, the first closeable gap UNDER the playhead (lanes in track order, locked/hidden
     * lanes skipped).
     */
    fun closeGap() {
        val project = session.currentProject() ?: return
        val pos = playback.currentPositionUs()
        val sel = selection.selectedClip()
        if (sel != null) {
            val track = project.timeline.findTrack(sel.trackId)
            if (track != null && app.clipforge.core.model.command.TrackLockGate.trackBlocksClipEdits(track)) {
                edits.showError(env.string(R.string.error_track_locked))
                return
            }
            if (CloseGapCommand.gapBefore(project, sel.trackId, sel.timelineStartUs) == null) {
                edits.showError(env.string(R.string.error_no_gap))
                return
            }
            edits.edit(CloseGapCommand(sel.trackId, sel.timelineStartUs))
            return
        }
        project.timeline.allTracks
            .firstOrNull { CloseGapCommand.gapBefore(project, it.id, pos) != null }
            ?.let { edits.edit(CloseGapCommand(it.id, pos)) }
            ?: edits.showError(env.string(R.string.error_no_gap))
    }

    // Trim (F0-5 relative window, unchanged semantics)

    fun updateTrimIn(fraction: Float) {
        val dur0 = selectedVideoClipDurationUs() ?: state.value.trimWindowUs
        state.update { s ->
            // Symmetric guard with updateTrimOut: the in-point can never reach the
            // out-point (applyTrim silently discards newIn >= newOut, so a Start
            // slider dragged past End used to just lose the edit).
            val upper = (s.trimOutUs - 1L).coerceIn(0L, dur0)
            s.copy(trimInUs = (fraction * dur0).toLong().coerceIn(0L, upper))
        }
        trimTargetClip()?.let { c ->
            // Scrub video AND audio to the trim preview position.
            playback.seekTo(c.timelineStartUs + (state.value.trimInUs / c.effectiveSpeed.coerceAtLeast(0.01)).toLong())
        }
    }

    fun updateTrimOut(fraction: Float) {
        val dur = selectedVideoClipDurationUs() ?: state.value.trimWindowUs
        state.update { s ->
            val newOut = (fraction * dur).toLong().coerceIn(0L, dur)
            s.copy(trimOutUs = maxOf(newOut, s.trimInUs + 1))
        }
        // NO-BLIND-CONTROLS: the out-handle drag scrubs like the in-handle — the preview
        // seeks to the would-be new out-point while the slider moves.
        trimTargetClip()?.let { c ->
            playback.seekTo(c.timelineStartUs + (state.value.trimOutUs / c.effectiveSpeed.coerceAtLeast(0.01)).toLong())
        }
    }

    private fun selectedVideoClipDurationUs(): Long? =
        trimTargetClip()?.let { it.sourceOutUs - it.sourceInUs }

    /** Applies the current trim as a real command on the model (undoable). */
    fun applyTrimIn() {
        val c = trimTargetClip() ?: return
        val s = state.value
        val newIn = c.sourceInUs + s.trimInUs
        applyTrim(c, newIn, c.sourceOutUs)
    }

    fun applyTrimOut() {
        val c = trimTargetClip() ?: return
        val s = state.value
        val newOut = c.sourceInUs + s.trimOutUs
        applyTrim(c, c.sourceInUs, newOut)
    }

    /** Shared trim path: runs the command, refreshes clip + duration. ANY clip subtype —
     *  TrimClipCommand works by clipId (the old VideoClip parameter silently redirected the
     *  trim sliders of a selected audio/text/subtitle clip onto the FIRST video clip). */
    private fun applyTrim(c: Clip, newIn: Long, newOut: Long) {
        if (newIn >= newOut) return
        edits.edit(TrimClipCommand(c.id, newIn, newOut))
    }

    /**
     * Edge-handle trim on the timeline: adjusts the clip's in/out by drag deltas (in timeline µs,
     * converted to source µs by speed).
     */
    fun trimClipByDelta(clipId: String, startDeltaUs: Long, endDeltaUs: Long) {
        val clip = selection.selectedClip()?.takeIf { it.id == clipId }
            ?: session.currentProject()?.let { inspector.findClip(it, clipId) } ?: return
        val speed = clip.effectiveSpeed.coerceAtLeast(0.01)
        val newIn = (clip.sourceInUs + (startDeltaUs * speed).toLong()).coerceAtLeast(0L)
        val newOut = clip.sourceOutUs + (endDeltaUs * speed).toLong()
        if (newIn >= newOut) return
        edits.edit(TrimClipCommand(clipId, newIn, newOut))
    }

    /**
     * one-tap "Trim start to playhead" — moves the selected clip's in-point to the current
     * playhead (no-op when the playhead sits outside the clip).
     */
    fun trimStartToPlayhead() {
        val clip = selection.selectedClip() ?: return
        val pos = playback.currentPositionUs()
        if (pos <= clip.timelineStartUs || pos >= clip.timelineStartUs + clip.durationOnTimelineUs) return
        val speed = clip.effectiveSpeed.coerceAtLeast(0.01)
        val newIn = (clip.sourceInUs + ((pos - clip.timelineStartUs) * speed).toLong())
            .coerceAtLeast(0L)
        if (newIn >= clip.sourceOutUs) return
        edits.edit(TrimClipCommand(clip.id, newIn, clip.sourceOutUs))
    }

    /** one-tap "Trim end to playhead" (see [trimStartToPlayhead]). */
    fun trimEndToPlayhead() {
        val clip = selection.selectedClip() ?: return
        val pos = playback.currentPositionUs()
        if (pos <= clip.timelineStartUs || pos >= clip.timelineStartUs + clip.durationOnTimelineUs) return
        val speed = clip.effectiveSpeed.coerceAtLeast(0.01)
        val newOut = clip.sourceInUs +
            ((pos - clip.timelineStartUs) * speed).toLong().coerceAtLeast(1L)
        if (newOut <= clip.sourceInUs) return
        edits.edit(TrimClipCommand(clip.id, clip.sourceInUs, newOut))
    }

    /**
     * Finds the visual layer whose sampled frame CONTAINS the canvas point (x, y in 0..1), cycling
     * through overlapping layers when the tap hits the already-selected one.
     */
    fun selectLayerAtCanvasPoint(x: Float, y: Float, select: (String?) -> Unit) {
        val project = session.currentProject() ?: return
        val pos = playback.currentPositionUs()
        val canvasAspect = state.value.canvasAspect
        // Visual layers top-to-bottom: text/subtitle tracks, overlay, video. Hidden tracks are not drawn.
        // Within each kind, the LAST track is drawn on top, so hit-test every kind bottom-to-top in
        // reverse order (M30: only videoTracks used to be reversed).
        val candidates = buildList {
            project.timeline.subtitleTracks.filterNot { it.hidden }.reversed().forEach { t -> t.clips.forEach { add(it.id) } }
            project.timeline.textTracks.filterNot { it.hidden }.reversed().forEach { t -> t.clips.forEach { add(it.id) } }
            project.timeline.overlayTracks.filterNot { it.hidden }.reversed().forEach { t -> t.clips.forEach { add(it.id) } }
            project.timeline.videoTracks.filterNot { it.hidden }.reversed().forEach { t -> t.clips.forEach { add(it.id) } }
        }.filter { id ->
            val clip = inspector.findClip(project, id) ?: return@filter false
            clip.enabled && clip !is app.clipforge.core.model.project.AudioClip &&
                pos >= clip.timelineStartUs && pos < clip.timelineStartUs + clip.durationOnTimelineUs
        }
        val hits = candidates.filter { id ->
            val t = inspector.transformUiFor(project, id, pos) ?: return@filter false
            // Canvas-space hit test: use an aspect-wide × 1-high pseudo-view so every value frameGeometry
            // returns lives in the SAME space as the tapped point (x*aspect, y).
            val geom = PipHandleGeometry.frameGeometry(
                viewW = canvasAspect, viewH = 1f,
                posX = t.positionX, posY = t.positionY, scale = t.scale, rotDeg = t.rotationDegrees,
                sourceAspect = t.sourceAspect, fitMode = t.fitMode, canvasAspect = canvasAspect,
                contentRect = t.contentRect, isText = t.isText, cornerRadius = t.cornerRadius,
                padPx = 0f, minHalfPx = 0.002f, rotOffsetPx = 0f,
            )
            // Tapped point minus the frame centre, both in aspect-space.
            val d = androidx.compose.ui.geometry.Offset(
                x * canvasAspect - geom.frameCenter.x,
                y - geom.frameCenter.y,
            )
            val rad = Math.toRadians(geom.rotDeg.toDouble())
            val cos = kotlin.math.cos(rad).toFloat()
            val sin = kotlin.math.sin(rad).toFloat()
            val localX = d.x * cos + d.y * sin
            val localY = -d.x * sin + d.y * cos
            kotlin.math.abs(localX) <= geom.halfW && kotlin.math.abs(localY) <= geom.halfH
        }
        when {
            hits.isEmpty() -> select(null)
            hits.size == 1 -> select(hits[0])
            else -> {
                // Cycle: the layer AFTER the currently selected one (or the
                // topmost when nothing selected / not among the hits).
                val current = state.value.selectedClipId
                val idx = current?.let { hits.indexOf(it) } ?: -1
                select(hits[(idx + 1).mod(hits.size)])
            }
        }
    }

    private companion object {
        const val MIN_SPLIT_US = 100_000L
    }
}
