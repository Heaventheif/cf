package app.clipforge.feature.editor

import android.content.Context
import android.view.SurfaceHolder
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import app.clipforge.core.model.command.AddTextClipCommand
import app.clipforge.core.model.command.SetTransformCommand
import app.clipforge.core.model.command.SetVideoClipExtraCommand
import app.clipforge.core.model.command.UpdateTextClipCommand
import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.SettingsRepository
import app.clipforge.feature.R
import app.clipforge.media.api.FrameExtractor
import app.clipforge.media.api.ResourceWatching
import app.clipforge.media.api.PreviewSession
import app.clipforge.core.model.rendering.TransientOverride
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import app.clipforge.core.model.effects.EffectMath
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks

/** Editor ViewModel for the full editor UI. */
class EditorViewModel(
    private val repository: app.clipforge.core.model.ProjectRepository,
    private val preview: PreviewSession,
    private val resourceMonitor: ResourceWatching,
    private val settings: SettingsRepository,
    /** The environment port (strings / streams / app dirs) — never a raw android Context. */
    private val env: EditorContext,
    /** Text bounds for the PiP overlay (AppDependencies.textMeasurement via the factory). */
    private val textBounds: (app.clipforge.core.model.project.TextClip, Int, Int, Boolean) -> FloatArray?,
    /** Freeze-frame extraction (AppDependencies.frameExtractor through the factory). */
    private val freezeFrame: FrameExtractor,
    /** Phase 1.3: injected dispatchers — deterministic (test) dispatchers replace Thread.sleep polling. */
    private val dispatchers: EditorDispatchers = EditorDispatchers(),
) : ViewModel() {

    /**
     * Pure timeline/selection projections: lanes, clip UIs, active texts, subtitle
     * cues, effect stacks, sampled transforms.
     */
    private val inspector = TimelineSelectionInspector(
        textContentRect = textBounds,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    // one-shot navigation event — consumed exactly once so returning from Relink cannot re-trigger
    // the redirect loop.
    private val _missingMediaEvent = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        replay = 0, extraBufferCapacity = 1
    )
    val missingMediaEvent: kotlinx.coroutines.flow.SharedFlow<Unit> = _missingMediaEvent

    // viewModelScope is the single owner for editor coroutines (cancelled in onCleared).
    private val scope: CoroutineScope get() = viewModelScope

    /** Timeline thumbnails/waveforms, shared with the timeline UI. */
    val timelineVisuals = TimelineVisuals(env)

    // Transient drag state: live preview values while a slider/handle is dragged; ONE
    // command on gesture end.
    /**
     * One override per frame at most: the drag pushes every live value here, the CONFLATED channel
     * keeps only the newest, and the forwarder below is the single consumer that calls the
     * preview.
     */
    private val transientOverrides = Channel<TransientOverride?>(Channel.CONFLATED)

    private val session: ProjectSessionCoordinator = ProjectSessionCoordinator(
        repository = repository,
        env = env,
        dispatchers = dispatchers,
        scope = scope,
        state = _uiState,
        missingMediaEvent = _missingMediaEvent,
        publishLoadedState = { project -> stateCoordinator.loadProjectState(project) },
        afterLoaded = {
            playback.ensurePolling()
            playback.reloadPreview()
        },
        refreshFromSession = { stateCoordinator.refreshFromSession() },
    )

    private val stateCoordinator: EditorStateCoordinator = EditorStateCoordinator(
        session = session,
        inspector = inspector,
        scope = scope,
        defaultDispatcher = dispatchers.default,
        state = _uiState,
        host = EditorStateHost(
            currentPositionUs = { playback.currentPositionUs() },
            cancelTransientIfOther = { id ->
                if (id != transientDrag.clipId) transientDrag.cancel()
            }
        ),
    )

    private val editGate: EditorEditGate = EditorEditGate(
        session = session,
        env = env,
        state = _uiState,
        applyEdit = { command -> repository.edit(command) },
        refresh = { stateCoordinator.refreshFromSession() },
        reloadPreview = { playback.reloadPreview() },
    )

    private val transientDrag: TransientDragSession = TransientDragSession(
        push = { override -> transientOverrides.trySend(withKeyerView(override)) },
        commit = { command -> editGate.edit(command) },
        // P2.8: a dragged clip WITH transform keyframes commits through the keyframe-aware
        // path (SetTransform + AddKeyframe at the playhead) — a plain SetTransformCommand
        // would snap the drag back to the interpolated curve on the next render.
        commitTransform = { clipId, transform ->
            val clip = session.liveProject()?.let {
                stateCoordinator.findClip(it, clipId)
            }
            // Video / still clips and PiP images carry transform keyframes (ClipKeyframes).
            val animated = app.clipforge.core.model.animation.ClipKeyframes.animatesTransform(clip)
            if (animated && _uiState.value.selectedClipId == clipId) {
                commitTransformWithKeyframes(transform)
            } else {
                editGate.edit(app.clipforge.core.model.command.SetTransformCommand(clipId, transform))
            }
        },
        // Layers panel (mask / chroma): the live drag lands as ONE SetVideoClipExtraCommand
        // through the same gated path setMask/setChromaKey use.
        commitExtra = { clipId, key, value ->
            editGate.edit(
                app.clipforge.core.model.command.SetVideoClipExtraCommand(clipId, key, value),
            )
        },
        // TextPanel style drag: UpdateTextClipCommand with the live style (one undo entry).
        commitTextStyle = { clipId, style ->
            editGate.edit(app.clipforge.core.model.command.UpdateTextClipCommand(clipId, style = style))
        },
        // TransitionsPanel duration drag: SetTransitionDurationCommand on the dragged edge.
        commitTransitionDuration = { isIncoming, durationUs ->
            val tr = clipProperties.selectedTransitionOnEdge(isIncoming = isIncoming)
                ?: return@TransientDragSession
            editGate.edit(
                app.clipforge.core.model.command.SetTransitionDurationCommand(
                    tr.id, durationUs.coerceIn(100_000L, 2_000_000L),
                ),
            )
        },
    )

    init {
        // The single path to the preview (ordering preserved: the null that
        // ends a gesture is forwarded after its last live value).
        scope.launch {
            for (override in transientOverrides) preview.setTransientOverride(override)
        }
        scope.launch {
            repository.autosaveState.collect { s ->
                _uiState.update { it.copy(autosaveState = s) }
                // DEFECT #9: ERROR is PERSISTENT — the edits are NOT on disk; the banner stays
                // until a successful save clears it (dismissError only hides it for the session).
                if (s == app.clipforge.core.model.AutoSaveState.ERROR) {
                    _uiState.update { it.copy(
                        errorMessage = env.string(R.string.error_unsaved_changes),
                    ) }
                }
            }
        }
        // previewQuality/performanceMode settings flow into the preview engine LIVE.
        scope.launch {
            settings.settings.collect { s ->
                preview.applyTuning(preview.tuningFor(s.previewQuality, s.performanceMode))
            }
        }
    }

    /**
     * Playback transport + preview lifecycle: the SurfaceHolder callback, single
     * polling loop, ResourceMonitor feed, seek/step/scrub and frame-level edits.
     */
    private val playback: PlaybackCoordinator = PlaybackCoordinator(
        preview = preview,
        resources = { resourceMonitor.refresh() },
        scope = scope,
        state = _uiState,
        inspector = inspector,
        session = session,
        selection = stateCoordinator,
        edits = editGate,
    )

    /**
     * Media-import pipeline: video / image / PiP / audio / SRT-VTT probing + import
     * command dispatch.
     */
    private val importer: MediaImportController = MediaImportController(
        env = env,
        session = session,
        scope = scope,
        state = _uiState,
        projectId = { session.projectId },
        edits = editGate,
        selection = stateCoordinator,
        playback = playback,
        ioDispatcher = dispatchers.io,
    )

    /**
     * Effects / keyframes / effect-keyframes mutations + panel read models:
     * stateless — reads the live session project, mutates through the ONE gated edit path.
     */
    private val effectStack: EffectStackController = EffectStackController(
        session = session,
        edits = editGate,
        selection = stateCoordinator,
        playback = playback,
        inspector = inspector,
    )

    /**
     * Timeline gesture/edit surface: split / freeze / delete / move / slip / slide / trim /
     * close-gap / cross-track move / duplicate + the canvas-point hit test.
     */
    private val interaction: TimelineInteractionController = TimelineInteractionController(
        session = session,
        env = env,
        freezeFrame = freezeFrame,
        scope = scope,
        state = _uiState,
        inspector = inspector,
        edits = editGate,
        selection = stateCoordinator,
        playback = playback,
    )

    /**
     * Transform / filter-preset / auto-duck orchestration.
     */
    private val transformFx: TransformEffectController = TransformEffectController(
        session = session,
        edits = editGate,
        selection = stateCoordinator,
        playback = playback,
        inspector = inspector,
        cancelTransient = { cancelTransient() },
    )

    /**
     * Canvas / track / text / subtitle command wrappers.
     */
    private val trackCaption: TrackCaptionController = TrackCaptionController(
        session = session,
        edits = editGate,
        playback = playback,
    )

    private val clipProperties: ClipPropertiesController = ClipPropertiesController(
        session = session,
        inspector = inspector,
        edits = editGate,
        selection = stateCoordinator,
    )

    private val transformEditing: TransformEditingController = TransformEditingController(
        inspector = inspector,
        edits = editGate,
        selection = stateCoordinator,
    )

    /** Called by the UI after handling the missing-media navigation. */
    fun consumeMissingMedia() = session.consumeMissingMedia()

    /** The preview surface lifecycle (delegates to the PlaybackCoordinator). */
    val surfaceCallback: SurfaceHolder.Callback get() = playback.surfaceCallback

    /**
     * Loads the current project. A null/unknown projectId is an error — no silent fallback.
     */
    fun loadProject(projectId: String?) = session.loadProject(projectId)

    /**
     * The Editor ↔ Relink reload deadlock: re-runs the full load path when the project
     * never actually loaded.
     */
    fun reloadAfterRelink() = session.reloadAfterRelink()

    // Selection + tools

    fun selectClip(clipId: String?) = stateCoordinator.selectClip(clipId)

    /** Closes the open tool panel. */
    fun closeTool() {
        // A lingering live drag/draft must never outlive its panel (dropped, not committed).
        cancelTransient()
        _uiState.update { it.copy(activeTool = null) }
    }

    /** Opens/closes a bottom tool panel. Tapping the active tool closes it. */
    fun openTool(tool: String?) {
        if (_uiState.value.activeTool != tool) {
            // Switching panels drops the previous panel's live drag/draft on the floor.
            cancelTransient()
        }
        _uiState.update { it.copy(
            activeTool = if (_uiState.value.activeTool == tool) null else tool,
        ) }
    }

    /** Clears the sticky error banner (UI audit: users need a way out). */
    fun dismissError() = editGate.dismissError()

    // Split / delete / move

    /** Splits the selected clip at the playhead (delegates to the interaction controller). */
    fun splitAtPlayhead() = interaction.splitAtPlayhead()

    // Freeze frame
    // Freeze frame

    /**
     * FREEZE FRAME — one tap: extracts the EXACT frame the preview shows at the playhead of a
     * video clip, saves it as a JPEG under imported/<projectId>/ (app-owned, deleted with the
     * project) and applies ONE undoable [FreezeFrameCommand] — split at the playhead + 2 s frozen
     * still inserted between the halves (later clips ripple right; see the command's documented
     * placement policy).
     */
    fun freezeFrameAtPlayhead() = interaction.freezeFrameAtPlayhead()

    /** Deletes the selected clip (gap preserved). */    /** Deletes the selected clip (gap preserved). */
    fun deleteSelectedClip() = interaction.deleteSelectedClip()

    /** Ripple delete: removes the clip and closes the gap. */
    fun rippleDeleteSelectedClip() = interaction.rippleDeleteSelectedClip()

    /** Moves the selected clip in time (drag from timeline). */
    fun moveClip(clipId: String, newStartUs: Long) {
        if (clipId != _uiState.value.canvasClipId) interaction.moveClip(clipId, newStartUs)
    }

    private fun isCanvasSelected(): Boolean =
        _uiState.value.let { it.selectedClipId != null && it.selectedClipId == it.canvasClipId }

    /** Trimming the canvas clip's start must not shift it: put it back where it was. */
    private fun keepCanvasPlace(clipId: String?, trim: () -> Unit) {
        val before = _uiState.value
        val start = before.clips
            .firstOrNull { it.id == clipId && it.id == before.canvasClipId }
            ?.timelineStartUs
        trim()
        if (clipId != null && start != null) interaction.moveClip(clipId, start)
    }

    // Advanced timeline edits: slip / slide / cross-track move / insertion placement
    // modes.

    /** Placement mode for insert-at-playhead: null | "insert" | "overwrite". */
    fun setInsertionMode(mode: String?) {
        _uiState.update { it.copy(insertionMode = mode) }
    }

    /** SLIP: shifts the selected clip's source window by [deltaUs]. */
    fun slipSelectedClip(deltaUs: Long) = interaction.slipSelectedClip(deltaUs)

    /** SLIP by whole frames: speed-aware like every trim. */
    fun slipSelectedClipByFrames(frames: Int) = interaction.slipSelectedClipByFrames(frames)

    /** SLIDE by whole frames. */
    fun slideSelectedClipByFrames(frames: Int) {
        if (!isCanvasSelected()) interaction.slideSelectedClipByFrames(frames)
    }

    /** SLIDE: moves the selected clip in time, clamped between its neighbours. */
    fun slideSelectedClip(deltaUs: Long) {
        if (!isCanvasSelected()) interaction.slideSelectedClip(deltaUs)
    }

    /** Moves a clip to another compatible track (video→video, audio→audio, overlay→overlay, text↔subtitle). */
    fun moveClipToTrack(clipId: String, targetTrackId: String) {
        if (clipId != _uiState.value.canvasClipId) {
            interaction.moveClipToTrack(clipId, targetTrackId)
        }
    }

    // Duplicate / close gap

    /** DUPLICATE CLIP: copies the selected clip right after the original. */
    fun duplicateSelectedClip() = interaction.duplicateSelectedClip()

    /** CLOSE GAP: ripple-removes the empty gap before the selected clip (or under the playhead). */
    fun closeGap() = interaction.closeGap()

    // Trim (F0-5 relative window, unchanged semantics)

    fun updateTrimIn(fraction: Float) = interaction.updateTrimIn(fraction)

    fun updateTrimOut(fraction: Float) = interaction.updateTrimOut(fraction)

    /** Applies the current trim as a real command on the model (undoable). */
    fun applyTrimIn() = interaction.applyTrimIn()

    fun applyTrimOut() = interaction.applyTrimOut()

    /**
     * Edge-handle trim on the timeline: adjusts the clip's in/out by drag deltas (in timeline µs,
     * converted to source µs by speed).
     */
    fun trimClipByDelta(clipId: String, startDeltaUs: Long, endDeltaUs: Long) {
        keepCanvasPlace(clipId) {
            interaction.trimClipByDelta(clipId, startDeltaUs, endDeltaUs)
        }
    }

    /** one-tap "Trim start to playhead" — moves the in-point to the current playhead. */
    fun trimStartToPlayhead() =
        keepCanvasPlace(_uiState.value.selectedClipId) { interaction.trimStartToPlayhead() }

    /** one-tap "Trim end to playhead" (see [trimStartToPlayhead]). */
    fun trimEndToPlayhead() = interaction.trimEndToPlayhead()

    // Speed / volume / fades / mute

    fun setSpeed(speed: Double) = clipProperties.setSpeed(speed)

    fun setVolume(volume: Double) = clipProperties.setVolume(volume)

    /**
     * P4.18: the AUDIO CLIP's own mute flag (AudioMixdown and AutoDuck honor it; the
     * track-level toggle stays separate).
     */
    fun setAudioClipMuted(muted: Boolean) = clipProperties.setAudioClipMuted(muted)

    fun setFades(fadeInUs: Long?, fadeOutUs: Long?) = clipProperties.setFades(fadeInUs, fadeOutUs)

    /** Fade curve of the selected audio clip (null = linear). */
    fun setFadeShape(shape: app.clipforge.core.model.audio.FadeShape?) = clipProperties.setFadeShape(shape)

    fun autoDuckSelectedMusic() = transformFx.autoDuckSelectedMusic()

    fun detachAudio() = clipProperties.detachAudio()

    fun toggleMuteTrack(trackId: String) = trackCaption.toggleMuteTrack(trackId)

    // Track management (spec §8: lock / hide / add / remove lanes)

    /** Locks or unlocks a track — locked lanes reject every clip edit. */
    fun toggleTrackLocked(trackId: String) = trackCaption.toggleTrackLocked(trackId)

    /** Hides or shows a track — hidden lanes skip preview AND export. */
    fun toggleTrackHidden(trackId: String) = trackCaption.toggleTrackHidden(trackId)

    /** Adds one empty track ("overlay"/"audio"/"text"/"subtitle"; the main video track is fixed). */
    fun addTrack(kind: String, name: String) = trackCaption.addTrack(kind, name)

    /** Removes a track (only EMPTY lanes — the command refuses non-empty ones). */
    fun removeTrack(trackId: String) = trackCaption.removeTrack(trackId)

    // Text

    fun addText(
        text: String,
        style: TextStyle,
        atUs: Long? = null,
        durationUs: Long = AddTextClipCommand.DEFAULT_TEXT_DURATION_US,
    ) {
        // M26: select the new clip so the panel keeps styling it live (the comment promised it).
        val added = trackCaption.addText(text, style, atUs, durationUs)
        if (added != null) selectClip(added)
    }

    fun updateText(
        clipId: String,
        text: String? = null,
        style: TextStyle? = null,
        durationUs: Long? = null,
    ) = trackCaption.updateText(clipId, text, style, durationUs)

    // Subtitles: import SRT/VTT, edit cues, save back to a file

    /** Imports an SRT/VTT file as cues on the subtitle track (undoable). */
    fun importSubtitles(uri: android.net.Uri) = importer.importSubtitles(uri)

    /** All cues on the (first) subtitle track, for the Subtitles panel. */
    fun subtitleCues(): List<SubtitleCueUi> =
        inspector.subtitleCues(session.currentProject())

    fun deleteSubtitleCue(clipId: String) = trackCaption.deleteSubtitleCue(clipId)

    /** Adds one cue at the playhead (spec §7 "add cues"). */
    fun addSubtitleCue(text: String, durationUs: Long) =
        trackCaption.addSubtitleCue(text, durationUs)

    /** Updates one cue's text, start or duration (spec §7 "edit subtitle text / times"). */
    fun updateSubtitleCue(clipId: String, text: String? = null, startUs: Long? = null, durationUs: Long? = null) =
        trackCaption.updateSubtitleCue(clipId, text, startUs, durationUs)

    /** Applies one style to every cue (spec §7 "styling / font size / color"). */
    fun styleAllSubtitles(style: TextStyle) = trackCaption.styleAllSubtitles(style)

    /** Serializes the first subtitle track to SRT/VTT text (null = no cues). */
    fun subtitlesAsText(format: app.clipforge.core.model.subtitles.SubtitleWriter.Format): String? =
        inspector.subtitlesAsText(session.currentProject(), format)

    /** Writes the serialized subtitles to [uri] (user-picked via CreateDocument). */
    fun saveSubtitlesTo(uri: android.net.Uri) = importer.saveSubtitlesTo(uri)

    // Effects / transitions

    // Effects / keyframes (mutations + read models live in EffectStackController)

    /** Adds (or re-adds) an effect on the selected clip. */
    fun addEffect(typeId: String) = effectStack.addEffect(typeId)

    fun setEffectParameter(effectInstanceId: String, key: String, value: Double) =
        effectStack.setEffectParameter(effectInstanceId, key, value)

    fun selectedClipEffects(): List<EffectUi> = effectStack.selectedClipEffects()

    /** The selected clip's AUDIO effects (AudioPanel section); edited through the same effect commands. */
    fun selectedAudioEffects(): List<EffectUi> = effectStack.selectedAudioEffects()

    /** Enables/disables an effect on the selected clip (undoable). */
    fun setEffectEnabled(effectInstanceId: String, enabled: Boolean) =
        effectStack.setEffectEnabled(effectInstanceId, enabled)

    /** Removes an effect from the selected clip (undoable). */
    fun removeEffect(effectInstanceId: String) = effectStack.removeEffect(effectInstanceId)

    /** Moves an effect up/down in the selected clip's stack (undoable). */
    fun moveEffect(effectInstanceId: String, up: Boolean) =
        effectStack.moveEffect(effectInstanceId, up)

    fun setTransition(typeId: String?, isIncoming: Boolean = false) =
        clipProperties.setTransition(typeId, isIncoming)

    /** The selected clip's transition on the requested edge (for chip state). */
    fun selectedTransitionOnEdge(isIncoming: Boolean): TransitionInstance? =
        clipProperties.selectedTransitionOnEdge(isIncoming)

    // Stage E: blend mode / mask / chroma key (composition-only extras the renderer executes for
    // preview AND export; the router forces GL).

    fun setBlendMode(mode: app.clipforge.core.model.rendering.BlendModes.BlendMode?) =
        transformEditing.setBlendMode(mode)

    /**
     * The selected clip's mask/chroma READ accessors — the Layers panel's sliders start from the
     * LIVE values.
     */
    fun selectedMask(): app.clipforge.core.model.rendering.Masks.Mask? =
        transformEditing.selectedMask()

    fun selectedChromaKey(): app.clipforge.core.model.rendering.ChromaKey.Settings? =
        transformEditing.selectedChromaKey()

    /** Reads-modifies-writes the selected clip's mask (one undo entry). */
    fun updateMask(
        update: (app.clipforge.core.model.rendering.Masks.Mask) -> app.clipforge.core.model.rendering.Masks.Mask,
    ) = transformEditing.updateMask(update)

    /** Reads-modifies-writes the selected clip's chroma key (one undo entry). */
    fun updateChromaKey(
        update: (app.clipforge.core.model.rendering.ChromaKey.Settings) -> app.clipforge.core.model.rendering.ChromaKey.Settings,
    ) = transformEditing.updateChromaKey(update)

    fun setMask(mask: app.clipforge.core.model.rendering.Masks.Mask?) =
        transformEditing.setMask(mask)

    fun setChromaKey(settings: app.clipforge.core.model.rendering.ChromaKey.Settings?) =
        transformEditing.setChromaKey(settings)

    /** Live background removal of the selected clip (non-destructive; preview and GL export). */
    fun selectedBackgroundRemoval():
        app.clipforge.core.model.rendering.BackgroundRemoval.Settings? =
        transformEditing.selectedBackgroundRemoval()

    fun updateBackgroundRemoval(
        update: (app.clipforge.core.model.rendering.BackgroundRemoval.Settings) ->
            app.clipforge.core.model.rendering.BackgroundRemoval.Settings,
    ) = transformEditing.updateBackgroundRemoval(update)

    fun setBackgroundRemoval(
        settings: app.clipforge.core.model.rendering.BackgroundRemoval.Settings?,
    ) = transformEditing.setBackgroundRemoval(settings)

    /** Whether the on-device subject model can run on this device (Layers panel hint). */
    fun backgroundRemovalAvailable(): Boolean = env.backgroundRemovalAvailable()

    /** Live model readiness of background removal (see EditorContext.backgroundRemovalStatus). */
    fun backgroundRemovalStatus(): kotlinx.coroutines.flow.Flow<app.clipforge.media.api.BackgroundRemovalSupport.Status?> =
        env.backgroundRemovalStatus()

    /** Starts the model download/warm-up once; called when the background-removal panel opens. */
    fun prepareBackgroundRemoval() = env.prepareBackgroundRemoval()

    fun retryBackgroundRemoval() = env.retryBackgroundRemoval()

    /** The selected clip's current blend mode (for the tool panel's state). */
    fun selectedBlendMode(): app.clipforge.core.model.rendering.BlendModes.BlendMode? =
        transformEditing.selectedBlendMode()

    // Keyframes (add/remove on the selected clip's transform)

    /**
     * Adds (or replaces) a keyframe on the selected clip at the playhead: the property's CURRENT
     * sampled value is baked in, so the visual state does not jump when the keyframe is added.
     */
    fun addKeyframeAtPlayhead(property: Keyframe.KeyframeProperty) =
        effectStack.addKeyframeAtPlayhead(property)

    fun removeKeyframe(clipId: String, keyframe: Keyframe) =
        effectStack.removeKeyframe(clipId, keyframe)

    /**
     * Edits an existing keyframe's value and/or time in place. A single undoable
     * command.
     */
    fun updateKeyframe(clipId: String, old: Keyframe, new: Keyframe) =
        effectStack.updateKeyframe(clipId, old, new)

    /** Keyframes of the selected clip, exposed to the panel. */
    fun selectedClipKeyframes(): List<Keyframe> = effectStack.selectedClipKeyframes()

    // Effect-intensity keyframes (spec §5 "Keyframes — effect properties"). timeUs is CLIP-LOCAL;
    // the value is the effect's normalized intensity.

    /** Adds an intensity keyframe at the playhead for one effect instance. */
    fun addEffectKeyframeAtPlayhead(effectInstanceId: String) =
        effectStack.addEffectKeyframeAtPlayhead(effectInstanceId)

    fun removeEffectKeyframe(effectInstanceId: String, timeUs: Long) =
        effectStack.removeEffectKeyframe(effectInstanceId, timeUs)

    fun updateEffectKeyframe(effectInstanceId: String, oldTimeUs: Long, new: Keyframe) =
        effectStack.updateEffectKeyframe(effectInstanceId, oldTimeUs, new)

    /** Intensity keyframes of one effect instance on the selected clip. */
    fun effectKeyframes(effectInstanceId: String): List<Keyframe> =
        effectStack.effectKeyframes(effectInstanceId)

    // Transform: position / scale / rotation / opacity editing

    /** The selected clip's STATIC transform (fallback + keyframe reset base). */
    fun selectedTransform(): app.clipforge.core.model.project.Transform? =
        inspector.transformOf(stateCoordinator.selectedClip())

    /**
     * The transform SAMPLED at the playhead: keyframed properties evaluate at the playhead, the
     * rest fall back to the static transform. The panel sliders start from these values.
     */
    fun sampledTransform(): app.clipforge.core.model.project.Transform? =
        effectStack.sampledTransform()

    /** Sets the selected clip's static transform (undoable). */
    /** Sets the selected clip's static transform (undoable). */
    fun setTransform(transform: app.clipforge.core.model.project.Transform) =
        transformEditing.setTransform(transform)

    /**
     * M28: Reset clears the transform keyframes TOO. Setting only the static transform on a
     * keyframed clip had no visible effect — the curve kept overriding it at the playhead.
     */
    /**
     * M28: Reset clears the transform keyframes TOO.
     */
    fun resetSelectedTransform(transform: app.clipforge.core.model.project.Transform) =
        transformEditing.resetSelectedTransform(transform)

    /** Static transform release that also lands keyframes at the playhead for animated props. */
    fun commitTransformWithKeyframes(transform: app.clipforge.core.model.project.Transform) =
        transformFx.commitTransformWithKeyframes(transform)

    // Transient drag: live preview during the gesture, ONE undoable command at gesture end. See
    // [TransientDragSession] for the semantics.

    /** Arms a live drag for [clipId] (a drag for another clip is cancelled). */
    fun beginTransient(clipId: String): Unit = transientDrag.begin(clipId)

    /**
     * Live drag values — pushed to the preview only (conflated to one update per frame): no
     * project change, no history entry, no autosave.
     */
    fun updateTransient(override: TransientOverride): Unit = transientDrag.update(override)

    /** Commits the whole gesture as exactly ONE undoable command. */
    fun commitTransient(): Unit = transientDrag.commit()

    // Chroma key aids, preview only: the diagnostic view of the keyed clip and the eyedropper.

    @Volatile private var keyerViewClip: String? = null
    @Volatile private var keyerView: String = app.clipforge.core.model.rendering.KeyerView.RESULT

    /** Shows [clipId] in a diagnostic keyer view (matte / original / checkerboard) in the preview. */
    fun setKeyerView(clipId: String, view: String) {
        keyerViewClip = clipId
        keyerView = view
        transientOverrides.trySend(TransientOverride(clipId = clipId, keyerView = view))
    }

    /** Back to the keyed result once the chroma panel leaves [clipId]. */
    fun clearKeyerView(clipId: String) {
        if (keyerViewClip != clipId) return
        keyerViewClip = null
        keyerView = app.clipforge.core.model.rendering.KeyerView.RESULT
        transientOverrides.trySend(TransientOverride(clipId = clipId, keyerView = keyerView))
    }

    /** A drag pushed for the clip keeps its diagnostic view; other clips never carry one. */
    private fun withKeyerView(override: TransientOverride?): TransientOverride? =
        if (override != null && override.clipId == keyerViewClip) override.copy(keyerView = keyerView) else override

    /**
     * Adds the picked image as a media source and sets it as the selected clip's cutout
     * background — ONE undo step.
     */
    fun importCutoutBackground(uri: android.net.Uri) {
        val clipId = stateCoordinator.selectedClip()?.id ?: return
        val current = transformEditing.selectedBackgroundRemoval()
            ?: app.clipforge.core.model.rendering.BackgroundRemoval.Settings()
        importer.importImageSource(uri) { source ->
            editGate.edit(
                app.clipforge.core.model.command.CompositeCommand(
                    "set background image ${source.displayName}",
                    listOf(
                        app.clipforge.core.model.command.RegisterImageSourceCommand(source),
                        app.clipforge.core.model.command.SetVideoClipExtraCommand(
                            clipId = clipId,
                            key = "backgroundRemoval",
                            value = ClipExtrasEncoder.backgroundRemoval(
                                current.copy(
                                    replacement = app.clipforge.core.model.rendering.BackgroundRemoval.REPLACE_IMAGE,
                                    backgroundSourceId = source.id,
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
    }

    /** True while a touch on the preview samples the key colour (the eyedropper overlay shows). */
    fun setKeyerEyedropper(active: Boolean) {
        _uiState.update { it.copy(keyerEyedropper = active) }
    }

    /** Median source colour under the canvas point (x right, y down, 0..1) of the selected clip. */
    fun sampleKeyColor(canvasX: Float, canvasY: Float, onResult: (Int?) -> Unit) {
        val clipId = stateCoordinator.selectedClip()?.id ?: return onResult(null)
        preview.sampleKeyColor(clipId, canvasX, canvasY, onResult)
    }

    /** Median source colour of the selected clip's frame border (the automatic screen colour). */
    fun sampleScreenColor(onResult: (Int?) -> Unit) {
        val clipId = stateCoordinator.selectedClip()?.id ?: return onResult(null)
        preview.sampleScreenColor(clipId, onResult)
    }

    /** Drops the gesture: no command, preview returns to the project state. */
    fun cancelTransient(): Unit = transientDrag.cancel()

    // Clip state (P5 "Clip state"): per-clip enabled toggle — a disabled clip keeps its
    // place/timing but is skipped by preview AND export.

    /** Enables/disables the selected clip (undoable, works for every clip kind). */
    /** Enables/disables the selected clip (undoable, works for every clip kind). */
    fun toggleSelectedClipEnabled(enabled: Boolean) =
        clipProperties.toggleSelectedClipEnabled(enabled)

    // Transition duration

    /** The transition currently set on the selected clip (out, else in). */
    /** The transition currently set on the selected clip (out, else in). */
    fun selectedTransition(): TransitionInstance? = clipProperties.selectedTransition()

    /** Sets the selected clip's transition duration (undoable). */
    fun setTransitionDuration(durationUs: Long) = clipProperties.setTransitionDuration(durationUs)

    /** Renames the open project (session-aware) for the top-bar title. */
    /** Renames the open project (session-aware) for the top-bar title. */
    fun renameProject(name: String) = session.renameProject(name)

    // Canvas (Phase 1.3: commands live in TrackCaptionController)

    fun setCanvas(aspectRatio: Canvas.AspectRatio, base: Int = 1080) =
        trackCaption.setCanvas(aspectRatio, base)

    /** The canvas background color (for the Canvas panel's swatch state). */
    fun canvasBackground(): String = trackCaption.canvasBackground()

    /** Sets the canvas background color (redesign engine-rendered, now authorable). */
    fun setCanvasBackground(hex: String) = trackCaption.setCanvasBackground(hex)

    /** One tap replaces the clip's five color controls with a preset bundle (ONE undoable step). */
    fun applyFilterPreset(preset: app.clipforge.core.model.effects.EffectMath.FilterPreset) =
        transformFx.applyFilterPreset(preset)

    /** Which filter preset (if any) currently matches the clip's color effects. */
    fun activeFilterPresetId(): String? = transformFx.activeFilterPresetId()

    /**
     * Finds the visual layer whose sampled frame CONTAINS the canvas point (x, y in 0..1), cycling
     * through overlapping layers when the tap hits the already-selected one.
     */
    fun selectLayerAtCanvasPoint(x: Float, y: Float) =
        interaction.selectLayerAtCanvasPoint(x, y) { selectClip(it) }

    /**
     * A tap on the preview selects the layer under the finger. Tapping a movable layer is an
     * explicit intent to place it, so its Transform tool opens at once (the on-canvas handles
     * appear only there, never while merely browsing). Tapping empty space just deselects.
     */
    fun tapLayerAtCanvasPoint(x: Float, y: Float) {
        selectLayerAtCanvasPoint(x, y)
        val selected = _uiState.value.selectedClip ?: return
        if (selected.id != _uiState.value.canvasClipId && _uiState.value.activeTool != Tools.TRANSFORM) {
            openTool(Tools.TRANSFORM)
        }
    }


    // Media import (plan probing + import dispatch live in MediaImportController)

    /** Imports a video into the CURRENT project (same path as Home's instant creation). */
    fun importVideo(uri: android.net.Uri, pip: Boolean = false) = importer.importVideo(uri, pip)

    /** PIP entry point: ONE picker for video or image (small picture at the playhead). */
    fun importPip(uri: android.net.Uri) = importer.importPip(uri)

    /** Imports an audio file as a new audio clip at the playhead. */
    fun importAudio(uri: android.net.Uri) = importer.importAudio(uri)

    /** Imports an image into the CURRENT project (still at the playhead / overlay / PiP). */
    fun importDrawing(uri: android.net.Uri) =
        importer.importImage(uri, pip = true, placement = app.clipforge.core.model.project.Transform())

    fun importImage(uri: android.net.Uri, asOverlay: Boolean = false, pip: Boolean = false) =
        importer.importImage(uri, asOverlay, pip)

    /** All sources imported into this project, for reuse without re-import. */
    /** Downloads [input]'s link into this project's media folder, then imports it. */
    fun downloadMedia(input: String) = importer.downloadMedia(input)

    fun mediaBin(): List<MediaBinEntry> =
        inspector.mediaBin(session.currentProject())

    /** Re-inserts an already imported source at the playhead (Media Bin). */
    fun insertFromMediaBin(entry: MediaBinEntry) = importer.insertFromMediaBin(entry)

    /** re-insert an imported source as a small PiP layer. */
    fun insertFromMediaBinAsPip(entry: MediaBinEntry) = importer.insertFromMediaBinAsPip(entry)

    // Playback (plan preview lifecycle + polling live in PlaybackCoordinator)

    // Single polling loop, tied to the ViewModel scope (cancelled in onCleared). Started once,
    // reads the player state — no per-toggle loops.
    private fun ensurePolling() = playback.ensurePolling()

    fun togglePlay() = playback.togglePlay()

    /** Seeks the playhead (timeline scrub / tap) — video AND audio share one clock in the controller. */
    fun seekTo(positionUs: Long) = playback.seekTo(positionUs)

    /** Exact frame stepping at the project's real frame rate (pauses first). */
    fun stepFrames(frames: Int) = playback.stepFrames(frames)

    // Frame-level editing: one-frame trim / move at the ACTIVE project frame rate —
    // zoom-independent (commands operate on µs, the timeline scale is a pure view transform).

    /** Trim the selected clip's START by [frames] frames (positive = later in-point). */
    fun trimStartByFrames(frames: Int) =
        keepCanvasPlace(_uiState.value.selectedClipId) { playback.trimStartByFrames(frames) }

    /** Trim the selected clip's END by [frames] frames (positive = later out-point). */
    fun trimEndByFrames(frames: Int) = playback.trimEndByFrames(frames)

    /** Move the selected clip left/right by [frames] frames on the timeline. */
    fun moveByFrames(frames: Int) {
        if (!isCanvasSelected()) playback.moveByFrames(frames)
    }

    /** Previous/Next frame with an optional 10-frame step. */
    fun stepFramesPrecise(frames: Int) = playback.stepFramesPrecise(frames)

    /** Current position as "mm:ss.f (frame n @ fps)" for the transport display. */
    fun positionFrameLabel(): String = playback.positionFrameLabel()

    fun scrubbing(active: Boolean) = playback.scrubbing(active)

    fun previewDiagnostics(): String = playback.previewDiagnostics()

    /**
     * LIVE playhead (µs, render-rate): draw-phase consumers (timeline playhead Canvas,
     * transport timecodes, trim snapping) read this so 20 Hz playback updates redraw instead
     * of recomposing the whole editor tree. UiState.positionUs is only a settled snapshot.
     */
    fun currentPositionUs(): Long = playback.currentPositionUs()

    /** Observable live playhead flow — Canvas/draw-phase consumers observe redraws, not recompositions. */
    val livePositionUs: kotlinx.coroutines.flow.StateFlow<Long> get() = playback.livePositionUs

    // History

    fun undo() {
        repository.undo()
        syncClipAfterHistory()
    }

    fun redo() {
        repository.redo()
        syncClipAfterHistory()
    }

    private fun syncClipAfterHistory() {
        stateCoordinator.refreshFromSession()
        playback.reloadPreview()
    }

    /**
     * DEFECT #9: the app moved to the BACKGROUND (ON_STOP). Flush pending edits NOW — the
     * repository runs the flush on its OWN scope (the ViewModel's scope may already be dead,
     * and process death can follow at any moment). Bounded retries + persistent ERROR state
     * live inside the coordinator.
     */
    fun onStop() {
        repository.flushPendingEdits()
    }

    override fun onCleared() {
        // Leaving the editor cancels any in-flight drag (the override must never outlive the screen
        // that started it).
        transientDrag.cancel()
        // DEFECT #9: same flush on ViewModel destruction — the repository scope outlives it.
        repository.flushPendingEdits()
        // Cancels the ViewModel scope (and the polling loop with it) before releasing the player.
        playback.release()
        super.onCleared()
    }

    /** Test hook: runs [onCleared] (protected in ViewModel) and cancels viewModelScope so its
     *  jobs die BEFORE the test swaps the Main dispatcher. onCleared() alone does not close
     *  viewModelScope (only ViewModel.clear() does), so the scope is cancelled explicitly and
     *  joined: a refresh finishing on a real Default thread can no longer resume on Main while
     *  resetMain() runs ("Dispatchers.Main is used concurrently with setting it"). */
    fun clearForTest() {
        onCleared()
        val job = viewModelScope.coroutineContext[kotlinx.coroutines.Job]
        job?.cancel()
        if (job != null && job.isActive) {
            kotlinx.coroutines.runBlocking { job.join() }
        }
    }

    /** Duplicates an effect on the selected clip (undoable). */
    fun duplicateEffect(effectInstanceId: String) = effectStack.duplicateEffect(effectInstanceId)

    /** True when a copied effect can be pasted onto [targetEffectId]. */
    fun canPasteEffectSettings(targetEffectId: String): Boolean = effectStack.canPasteEffectSettings(targetEffectId)

    /** Copies an effect's parameters and keyframes to the session clipboard. */
    fun copyEffectSettings(effectInstanceId: String) = effectStack.copyEffectSettings(effectInstanceId)

    /** Pastes the copied settings onto an effect of the selected clip (undoable). */
    fun pasteEffectSettings(targetEffectId: String) = effectStack.pasteEffectSettings(targetEffectId)

    /** Sets (null: removes) the entrance / exit / loop animation of the selected text clip (undoable). */
    /** Grades the selected clip's `effect.lut` with stored LUT [lutId] (null removes it). Undoable. */
    fun setClipLut(lutId: String?) {
        val sel = stateCoordinator.selectedClip() ?: return
        editGate.edit(app.clipforge.core.model.command.SetClipLutCommand(sel.id, lutId))
    }

    /** Copies a picked `.cube` file into the app's LUT folder (validated by parsing) and grades the selected clip with it. */
    fun importLutForSelectedClip(uri: android.net.Uri) {
        val sel = stateCoordinator.selectedClip() ?: return
        scope.launch {
            val stored = withContext(dispatchers.io) { env.importLut(uri.toString()) }
            if (stored == null) _uiState.update { it.copy(errorMessage = env.string(R.string.error_lut_import)) }
            else editGate.edit(app.clipforge.core.model.command.SetClipLutCommand(sel.id, stored))
        }
    }

    fun setTextAnimation(settings: app.clipforge.core.model.animation.TextAnimation.Settings?) {
        val sel = stateCoordinator.selectedClip() as? app.clipforge.core.model.project.TextClip ?: return
        editGate.edit(app.clipforge.core.model.command.SetTextAnimationCommand(sel.id, settings))
    }

    companion object {
        fun factory(context: Context, dependencies: app.clipforge.feature.navigation.AppDependencies): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                // Supplied by the caller (app composition root).
                val repository = dependencies.projectRepository
                val settings = dependencies.settingsRepository
                // The edit-time present cap is no longer hardcoded here — the settings Flow observer in the
                // ViewModel init feeds it (and the governor base / decoder cap / render bound) via
                // applyTuning; the MEDIUM+BALANCED defaults reproduce the old 12 fps cap exactly, so
                // cold-start behaviour is unchanged. Phase 1.2: EVERY engine part comes from the
                // dependency graph (AppDependencies) — the factory never touches DefaultMediaEngine
                // or a concrete engine class.
                val preview = dependencies.previewSessionFactory()
                val monitor = dependencies.resourceWatchFactory()
                val textRenderer = dependencies.textMeasurement
                return EditorViewModel(
                    repository = repository,
                    preview = preview,
                    resourceMonitor = monitor,
                    settings = settings,
                    env = EditorContext.of(context.applicationContext, dependencies),
                    textBounds = { clip, width, height, isSubtitle ->
                        textRenderer.measureBounds(clip, width, height, isSubtitle)
                    },
                    freezeFrame = dependencies.frameExtractor,
                ) as T
            }
        }
    }
}
