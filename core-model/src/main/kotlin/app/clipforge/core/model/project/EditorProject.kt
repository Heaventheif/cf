package app.clipforge.core.model.project

import app.clipforge.core.model.serialization.AspectRatioSerializer
import app.clipforge.core.model.serialization.FitModeSerializer
import app.clipforge.core.model.serialization.InterpolationSerializer
import app.clipforge.core.model.serialization.LenientKeyframesSerializer
import app.clipforge.core.model.serialization.TextAlignmentSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Current schema version of the on-disk project format. */
object ProjectSchemaVersion {
    const val CURRENT = 3
}

/**
 * Root of the ClipForge project model. All times are Long microseconds. Immutable data
 * classes; every mutation goes through EditingCommands.
 */
@Serializable
data class EditorProject(
    val metadata: ProjectMetadata,
    val mediaSources: MediaSources = MediaSources(),
    val timeline: Timeline = Timeline(),
    val effects: List<EffectInstance> = emptyList(),
    val transitions: List<TransitionInstance> = emptyList(),
    val canvas: Canvas = Canvas(),
    /**
     * True once the USER explicitly picked a canvas (aspect / size). The first clip may only
     * auto-define the canvas while this is false — comparing the canvas with the default value
     * could not tell "never touched" from "user chose exactly 16:9 1080p" (review BUG 3).
     */
    val canvasChosen: Boolean = false,
    /** Unknown fields preserved across load/save (forward compatibility). */
    val extras: Map<String, JsonElement> = emptyMap(),
) {
    val schemaVersion: Int get() = metadata.schemaVersion

    /**
     * The clip's effect chain in THE clip's order (WP2): `clip.effectIds` is the single source
     * of truth for chain order — ReorderEffectCommand edits it — and every consumer (preview,
     * GL composition, Transformer export, backend router, UI listing) must resolve ids against
     * [effects] in THIS order, never in [effects]' own order.
     */
    fun effectsInClipOrder(clip: Clip): List<EffectInstance> {
        if (clip.effectIds.isEmpty()) return emptyList()
        val byId = effects.associateBy { it.id }
        return clip.effectIds.mapNotNull { byId[it] }
    }

    /**
     * Restore the STRUCTURAL state of [snapshot] (timeline, effects, transitions, canvas,
     * canvasChosen, extras) into THIS project while keeping the CURRENT identity state:
     *
     * - `metadata` always comes from THIS project (a rename done through
     *   replaceProjectPreservingHistory must survive undo of any earlier edit).
     * - `mediaSources` MEMBERSHIP comes from the snapshot (sources added after the snapshot
     *   are dropped; sources removed after it come back), but for ids present in BOTH, the
     *   CURRENT entry wins (a relink's new URI must survive undo of any earlier edit).
     *
     * This is the single undo-restore rule for every snapshot-style command.
     */
    fun restoreFrom(snapshot: EditorProject): EditorProject {
        fun <T> merge(current: List<T>, old: List<T>, id: (T) -> String): List<T> {
            val currentById = current.associateBy(id)
            // Membership AND order come from the snapshot; for ids present in both, the
            // CURRENT entry (relinked URI and other fields) wins.
            return old.map { currentById[id(it)] ?: it }
        }
        return snapshot.copy(
            metadata = this.metadata,
            mediaSources = MediaSources(
                videos = merge(this.mediaSources.videos, snapshot.mediaSources.videos) { it.id },
                images = merge(this.mediaSources.images, snapshot.mediaSources.images) { it.id },
                audio = merge(this.mediaSources.audio, snapshot.mediaSources.audio) { it.id },
            ),
        )
    }
}

@Serializable
data class ProjectMetadata(
    val projectId: String,
    val name: String,
    val createdAt: Long,   // epoch millis
    val updatedAt: Long,   // epoch millis
    val schemaVersion: Int = 3,
)

@Serializable
data class MediaSources(
    val videos: List<VideoSource> = emptyList(),
    val images: List<ImageSource> = emptyList(),
    val audio: List<AudioSource> = emptyList(),
)

@Serializable
data class VideoSource(
    val id: String,
    val uri: String,
    val displayName: String,
    val durationUs: Long,
    val width: Int,
    val height: Int,
    val fps: Double,
    val rotationDegrees: Int = 0,
    val hasAudio: Boolean = false,
    val mimeType: String = "video/mp4",
)

@Serializable
data class ImageSource(
    val id: String,
    val uri: String,
    val displayName: String,
    val width: Int,
    val height: Int,
    val mimeType: String = "image/jpeg",
)

@Serializable
data class AudioSource(
    val id: String,
    val uri: String,
    val displayName: String,
    val durationUs: Long,
    val mimeType: String = "audio/mpeg",
)

// Timeline

@Serializable
data class Timeline(
    val videoTracks: List<VideoTrack> = emptyList(),
    val audioTracks: List<AudioTrack> = emptyList(),
    val textTracks: List<TextTrack> = emptyList(),
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val overlayTracks: List<OverlayTrack> = emptyList(),
) {
    /** Total timeline duration in microseconds (end of the last clip). */
    val durationUs: Long
        get() = sequenceOf(videoTracks, audioTracks, textTracks, subtitleTracks, overlayTracks)
            .flatten()
            .flatMap { it.clips }
            .maxOfOrNull { it.timelineStartUs + it.durationOnTimelineUs }
            ?: 0L

    /**
     * Length of what is actually RENDERED (preview + export): disabled clips and hidden tracks are
     * skipped, exactly like the render plan does.
     */
    val renderedDurationUs: Long
        get() = sequenceOf<List<Track>>(videoTracks, audioTracks, textTracks, subtitleTracks, overlayTracks)
            .flatten()
            .filterNot { it.hidden }
            .flatMap { it.clips.asSequence() }
            .filter { it.enabled }
            .maxOfOrNull { it.timelineStartUs + it.durationOnTimelineUs }
            ?: 0L
}

interface Track {
    val id: String
    val name: String
    val clips: List<Clip>
    val locked: Boolean
    val hidden: Boolean
}

@Serializable
data class VideoTrack(
    override val id: String,
    override val name: String = "Video",
    override val clips: List<VideoClip> = emptyList(),
    override val locked: Boolean = false,
    override val hidden: Boolean = false,
) : Track

@Serializable
data class AudioTrack(
    override val id: String,
    override val name: String = "Audio",
    override val clips: List<AudioClip> = emptyList(),
    override val locked: Boolean = false,
    override val hidden: Boolean = false,
    val muted: Boolean = false,
) : Track

@Serializable
data class TextTrack(
    override val id: String,
    override val name: String = "Text",
    override val clips: List<TextClip> = emptyList(),
    override val locked: Boolean = false,
    override val hidden: Boolean = false,
) : Track

@Serializable
data class SubtitleTrack(
    override val id: String,
    override val name: String = "Subtitles",
    override val clips: List<TextClip> = emptyList(),
    override val locked: Boolean = false,
    override val hidden: Boolean = false,
) : Track

@Serializable
data class OverlayTrack(
    override val id: String,
    override val name: String = "Overlay",
    override val clips: List<OverlayClip> = emptyList(),
    override val locked: Boolean = false,
    override val hidden: Boolean = false,
) : Track

// Clips — every clip carries sourceRef, ranges, timing, transform, effects, transitions. Later
// phases extend via optional fields only (never breaking changes).

interface Clip {
    val id: String
    val trackId: String
    val sourceRef: String?       // id of a MediaSource (null for pure text)
    val sourceInUs: Long         // in-point in the source
    val sourceOutUs: Long        // out-point in the source
    val timelineStartUs: Long    // placement on the timeline
    val speed: Double            // 0.25..4.0, 1.0 = original
    val transform: Transform
    val effectIds: List<String>  // effects applied to this clip
    val transitionInId: String?
    val transitionOutId: String?
    val extras: Map<String, JsonElement>
    /**
     * Per-clip visibility/state (P5, "Clip state"): a DISABLED clip keeps its place and timing
     * on the timeline but is skipped by preview AND export (the same rule as a hidden track, at
     * clip granularity).
     */
    val enabled: Boolean get() = true

    /** Duration this clip occupies on the timeline, respecting speed. */
    val durationOnTimelineUs: Long
        get() = if (speed > 0.0) ((sourceOutUs - sourceInUs) / speed).toLong() else 0L

    /**
     * Speed that applies to the timeline ↔ source window mapping (M2). Video and audio clips
     * honour [speed]; text and overlay clips ignore it (their duration is the plain source span).
     */
    val effectiveSpeed: Double
        get() = if (this is VideoClip || this is AudioClip) speed else 1.0
}

@Serializable
data class VideoClip(
    override val id: String,
    override val trackId: String,
    override val sourceRef: String,
    override val sourceInUs: Long = 0L,
    override val sourceOutUs: Long = 0L,
    override val timelineStartUs: Long = 0L,
    override val speed: Double = 1.0,
    override val transform: Transform = Transform(),
    override val effectIds: List<String> = emptyList(),
    override val transitionInId: String? = null,
    override val transitionOutId: String? = null,
    override val extras: Map<String, JsonElement> = emptyMap(),
    /** Detached/original audio behavior: null = follow video. */
    val volume: Double? = null,
    /** Transform keyframes ; empty = static transform. */
    @Serializable(with = LenientKeyframesSerializer::class)
    val keyframes: List<Keyframe>? = null,
    override val enabled: Boolean = true,
) : Clip

@Serializable
data class AudioClip(
    override val id: String,
    override val trackId: String,
    override val sourceRef: String,
    override val sourceInUs: Long = 0L,
    override val sourceOutUs: Long = 0L,
    override val timelineStartUs: Long = 0L,
    override val speed: Double = 1.0,
    override val transform: Transform = Transform(),
    override val effectIds: List<String> = emptyList(),
    override val transitionInId: String? = null,
    override val transitionOutId: String? = null,
    override val extras: Map<String, JsonElement> = emptyMap(),
    val volume: Double = 1.0,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    /** Fade curve name ([app.clipforge.core.model.audio.FadeShape]); null = linear (older files). */
    val fadeShape: String? = null,
    val muted: Boolean = false,
    /**
     * VOLUME keyframes: [Keyframe.timeUs] is CLIP-LOCAL, value is a 0..1 volume MULTIPLIER
     * composed with [volume] and the fades (see the shared gain evaluation in the media module).
     * null = static volume only — older files deserialize unchanged, and a clip without keyframes
     * serializes exactly like today.
     */
    @Serializable(with = LenientKeyframesSerializer::class)
    val volumeKeyframes: List<Keyframe>? = null,
    override val enabled: Boolean = true,
) : Clip

@Serializable
data class TextClip(
    override val id: String,
    override val trackId: String,
    override val sourceRef: String? = null,
    override val sourceInUs: Long = 0L,
    override val sourceOutUs: Long = 0L,
    override val timelineStartUs: Long = 0L,
    override val speed: Double = 1.0,
    override val transform: Transform = Transform(),
    override val effectIds: List<String> = emptyList(),
    override val transitionInId: String? = null,
    override val transitionOutId: String? = null,
    override val extras: Map<String, JsonElement> = emptyMap(),
    val text: String = "",
    val style: TextStyle = TextStyle(),
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    override val enabled: Boolean = true,
) : Clip {
    override val durationOnTimelineUs: Long
        get() = sourceOutUs - sourceInUs
}

@Serializable
data class OverlayClip(
    override val id: String,
    override val trackId: String,
    override val sourceRef: String,   // image source id (logo/watermark)
    override val sourceInUs: Long = 0L,
    override val sourceOutUs: Long = DEFAULT_OVERLAY_DURATION_US,
    override val timelineStartUs: Long = 0L,
    override val speed: Double = 1.0,
    override val transform: Transform = Transform(),
    override val effectIds: List<String> = emptyList(),
    override val transitionInId: String? = null,
    override val transitionOutId: String? = null,
    override val extras: Map<String, JsonElement> = emptyMap(),
    override val enabled: Boolean = true,
    /**
     * Transform keyframes of a PiP image (ClipForge 3.2 "PiP animation"); null = static transform.
     * Times are clip-local like [VideoClip.keyframes] and are sampled by the same evaluator, so
     * the preview and the composition export animate the image identically.
     */
    @Serializable(with = LenientKeyframesSerializer::class)
    val keyframes: List<Keyframe>? = null,
) : Clip {
    override val durationOnTimelineUs: Long
        get() = sourceOutUs - sourceInUs

    companion object {
        const val DEFAULT_OVERLAY_DURATION_US = 5_000_000L
    }
}

// Transform, style, effects, transitions, canvas, keyframes

@Serializable
data class Transform(
    val positionX: Float = 0.5f,   // normalized 0..1 canvas coordinates
    val positionY: Float = 0.5f,
    val scale: Float = 1.0f,
    val rotationDegrees: Float = 0.0f,
    val opacity: Float = 1.0f,     // 0..1
    @Serializable(with = FitModeSerializer::class)
    val fitMode: FitMode = FitMode.FIT,
    /**
     * PiP shape (P5 "Shape and corners"): rounded-corner radius as a fraction of the layer's shorter side
     * (0 = square corners, 0.5 = capsule).
     */
    val cornerRadius: Float = 0.0f,
    /** Frame crop: the kept window of the source, normalized 0..1 (top-down). */
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f,
    /** Mirrors the source horizontally. */
    val flipHorizontal: Boolean = false,
) {
    val isCropped: Boolean get() = cropLeft > 0f || cropTop > 0f || cropRight < 1f || cropBottom < 1f

    enum class FitMode { FIT, FILL, CROP }
}

@Serializable
data class TextStyle(
    val fontFamily: String? = null,   // null = system default
    val fontSizeSp: Float = 16f,
    val colorHex: String = "#FFFFFF",
    val backgroundColorHex: String? = null,
    val strokeColorHex: String? = null,
    val strokeWidthPx: Float = 0f,
    val shadowRadiusPx: Float = 0f,
    @Serializable(with = TextAlignmentSerializer::class)
    val alignment: TextAlignment = TextAlignment.CENTER,
    val rtl: Boolean = false,
    val bold: Boolean = false,
) {
    enum class TextAlignment { START, CENTER, END }
}

@Serializable
data class EffectInstance(
    val id: String,
    val typeId: String,              // FeatureRegistry id, e.g. "effect.brightness"
    val parameters: Map<String, Double> = emptyMap(),  // normalized -1..1 / 0..1
    @Serializable(with = LenientKeyframesSerializer::class)
    val keyframes: List<Keyframe> = emptyList(),
    val enabled: Boolean = true,
)

@Serializable
data class TransitionInstance(
    val id: String,
    val typeId: String,              // e.g. "transition.fade"
    val durationUs: Long = 500_000L,
    val parameters: Map<String, Double> = emptyMap(),
)

@Serializable
data class Keyframe(
    val property: KeyframeProperty,
    val timeUs: Long,
    val value: Double,
    @Serializable(with = InterpolationSerializer::class)
    val interpolation: Interpolation = Interpolation.LINEAR,
) {
    /** Transformable properties + effect intensity + audio volume. */
    enum class KeyframeProperty {
        POSITION_X, POSITION_Y, SCALE, ROTATION, OPACITY, EFFECT_INTENSITY, VOLUME,
    }
    enum class Interpolation { LINEAR, EASE_IN, EASE_OUT, EASE_IN_OUT }
}

@Serializable
data class Canvas(
    @Serializable(with = AspectRatioSerializer::class)
    val aspectRatio: AspectRatio = AspectRatio.R16_9,
    val width: Int = 1920,
    val height: Int = 1080,
    val backgroundHex: String = "#000000",
) {
    enum class AspectRatio(val label: String, val ratio: Double) {
        R16_9("16:9", 16.0 / 9.0),
        R9_16("9:16", 9.0 / 16.0),
        R1_1("1:1", 1.0),
        R4_5("4:5", 4.0 / 5.0),
        R3_4("3:4", 3.0 / 4.0),
        R4_3("4:3", 4.0 / 3.0),
        CUSTOM("Custom", 0.0),
    }

    companion object {
        fun from(aspect: AspectRatio, base: Int = 1080): Canvas = when (aspect) {
            AspectRatio.R16_9 -> Canvas(aspect, base * 16 / 9, base)
            AspectRatio.R9_16 -> Canvas(aspect, base, base * 16 / 9)
            AspectRatio.R1_1 -> Canvas(aspect, base, base)
            AspectRatio.R4_5 -> Canvas(aspect, base * 4 / 5, base)
            AspectRatio.R3_4 -> Canvas(aspect, base * 3 / 4, base)
            AspectRatio.R4_3 -> Canvas(aspect, base * 4 / 3, base)
            AspectRatio.CUSTOM -> Canvas(aspect)
        }
    }
}
