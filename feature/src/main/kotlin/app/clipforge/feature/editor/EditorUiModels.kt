package app.clipforge.feature.editor

import app.clipforge.core.model.project.TextStyle

/** A track lane rendered on the timeline. */
data class TrackLane(
    val trackId: String,
    val name: String,
    val kind: String,          // "video" | "audio" | "text" | "subtitle"
    val muted: Boolean = false,
    val locked: Boolean = false,   // locked lanes reject clip edits
    val hidden: Boolean = false,   // hidden lanes skip preview + export
)

/** A clip as rendered on the timeline (id, label, placement, selection). */
data class ClipUi(
    val id: String,
    val trackId: String,
    val label: String,
    val timelineStartUs: Long,
    val durationUs: Long,
    val kind: String,
    val selected: Boolean,
    /** Clip state: false = the clip is skipped by preview AND export. */
    val enabled: Boolean = true,
    val volume: Double = 1.0,
    val speed: Double = 1.0,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    /** Fade curve of an audio clip ([app.clipforge.core.model.audio.FadeShape] name); null = linear. */
    val fadeShape: String? = null,
    val text: String? = null,
    val textStyle: TextStyle? = null,
    /** Entrance / exit / loop animation of a text clip (null = none). */
    val textAnimation: app.clipforge.core.model.animation.TextAnimation.Settings? = null,
    /** Source URI (for timeline thumbnails / waveforms; null for text). */
    val sourceUri: String? = null,
    /** In-point in the source (thumbnail time for video clips). */
    val sourceInUs: Long = 0L,
    /** Source window length (sourceOut − sourceIn; waveform window). */
    val sourceDurationUs: Long = 0L,
    /** FULL source-file duration (audio waveform envelope); 0 = unknown → windowed fallback. */
    val fullSourceDurationUs: Long = 0L,
    /** Source µs left AFTER the out-point (M23 end-trim drag bound); MAX_VALUE = unbounded. */
    val sourceRemainingUs: Long = Long.MAX_VALUE,
    /** Keyframe times CLIP-LOCAL (drawn as diamonds on the clip). */
    val keyframeTimesUs: List<Long> = emptyList(),
    /** Transition badges at the clip's start/end edge. */
    val hasTransitionIn: Boolean = false,
    val hasTransitionOut: Boolean = false,
    /** Applied effects count ("fx" badge on the clip). */
    val effectCount: Int = 0,
    /** P4.18: the AUDIO clip's own mute flag (distinct from the track lane's). */
    val clipMuted: Boolean = false,
)

/** Text/subtitle visible at the playhead (drawn over the preview). */
data class ActiveText(
    val id: String,
    val text: String,
    val style: TextStyle,
    val subtitle: Boolean,
)

data class UiState(
    val isPlaying: Boolean = false,
    val positionUs: Long = 0L,
    val durationUs: Long = 0L,          // total timeline duration
    val trimInUs: Long = 0L,            // relative to clip sourceIn (trim tool)
    val trimOutUs: Long = 0L,
    val trimWindowUs: Long = 0L,        // source duration of the clip the trim tool edits
    val activeTexts: List<ActiveText> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val sessionRevision: Long = 0L,     // bumps on every edit/undo/redo
    val hasProject: Boolean = false,
    val importing: Boolean = false,
    val errorMessage: String? = null,
    val missingMedia: Boolean = false,
    val selectedClipId: String? = null,
    val tracks: List<TrackLane> = emptyList(),
    val clips: List<ClipUi> = emptyList(),
    /** The project's name — shown in the editor top bar. */
    val projectName: String? = null,
    /** The canvas width/height as persisted (spec sub-line + aspect badge). */
    val canvasWidth: Int = 1920,
    val canvasHeight: Int = 1080,
    /** Active bottom-tool panel id (null = closed). */
    val activeTool: String? = null,
    /** True while a touch on the preview samples the chroma key colour. */
    val keyerEyedropper: Boolean = false,
    /**
     * Placement mode for media inserted at the playhead: null = place freely, "insert"
     * = push later clips right, "overwrite" = clear the target range first.
     */
    val insertionMode: String? = null,
    /** Device pressure: true = low RAM / thermal throttling active. */
    val memoryPressure: Boolean = false,
    val thermalPressure: Boolean = false,
    val autosaveState: app.clipforge.core.model.AutoSaveState =
        app.clipforge.core.model.AutoSaveState.IDLE,
    /**
     * True when the GL composition engine renders the preview VIDEO. The Compose text overlay is
     * then HIDDEN (the GL scene already draws text — drawing it twice would duplicate every
     * caption).
     */
    val glPreview: Boolean = false,
    /** The project canvas aspect (width/height) for the preview box. */
    val canvasAspect: Float = 16f / 9f,
    /** non-fatal preview problem (decoder failure) surfaced to the UI. */
    val previewError: String? = null,
    /** Live preview telemetry (FPS/perf string, shown neutral). NOT an error (M20). */
    val previewPerf: String? = null,
    /** Number of audio clips intentionally reduced by the bounded preview-player budget. */
    val previewAudioCappedCount: Int = 0,
    /**
     * PiP direct manipulation: the SELECTED clip's transform SAMPLED at the playhead + the layer's
     * rendered aspect (source w/h), refreshed whenever selection/position edits — the on-canvas
     * drag/resize/rotate overlay is drawn from THIS, never from stale reads.
     */
    val selectedTransformUi: TransformUi? = null,
) {
    /** The first video/image clip: the project's canvas, pinned in place. */
    val canvasClipId: String?
        get() = clips.filter { it.kind == "video" || it.kind == "image" }
            .minByOrNull { it.timelineStartUs }
            ?.id

    val trimInFraction: Float get() = if (trimWindowUs > 0) trimInUs.toFloat() / trimWindowUs else 0f
    val trimOutFraction: Float get() = if (trimWindowUs > 0) trimOutUs.toFloat() / trimWindowUs else 1f
    val selectedClip: ClipUi? get() = clips.firstOrNull { it.selected }
}

/** Transform values for the on-canvas PiP overlay (0..1 canvas space). */
data class TransformUi(
    val positionX: Float,
    /** TOP-DOWN canvas space — same convention as RenderScene.fitRect
     * (positionY = 0 = canvas top); PipHandleGeometry consumes it directly. */
    val positionY: Float,
    val scale: Float,
    val rotationDegrees: Float,
    val opacity: Float,
    val cornerRadius: Float,
    val fitMode: app.clipforge.core.model.project.Transform.FitMode,
    /** The layer's source aspect (w/h, EXIF rotation applied). */
    val sourceAspect: Float,
    /**
     * TIGHT content rect inside the layer as fractions (left, top, right, bottom, 0..1). Text and
     * subtitle layers are canvas-sized bitmaps with the words in a small part of them — the
     * selection frame must hug the words, not the empty canvas.
     */
    val contentRect: FloatArray? = null,
    /** True for text / subtitle layers (6 handles) vs picture layers (8 handles). */
    val isText: Boolean = false,
)

/** One subtitle cue as shown in the Subtitles panel. */
data class SubtitleCueUi(
    val id: String,
    val text: String,
    val startUs: Long,
    val durationUs: Long,
    val style: TextStyle,
)

/**
 * The selected clip's effect stack for the Effects panel: each entry carries the live
 * parameter values and the schema's min/max/display name so the panel can build sliders
 * without knowing engine details.
 */
data class EffectUi(
    val id: String,
    val typeId: String,
    val label: String,
    val enabled: Boolean,
    val params: List<ParamUi>,
) {
    data class ParamUi(
        val key: String,
        val label: String,
        val value: Double,
        val min: Double,
        val max: Double,
    )
}

/** One entry of the in-project Media Bin. */
data class MediaBinEntry(
    val sourceId: String,
    val label: String,
    val kind: String,           // "video" | "image" | "audio"
    val uri: String,
    val width: Int = 0,
    val height: Int = 0,
    val durationUs: Long = 0L,
)
