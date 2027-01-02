package app.clipforge.feature.editor

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.Track
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.rendering.BlendModes

/**
 * TimelineSelectionInspector: the PURE projection from (EditorProject,
 * selectedClipId, positionUs) to the UI state nested classes — [TrackLane],
 * [ClipUi], [ActiveText], [SubtitleCueUi],
 * [EffectUi] and [TransformUi].
 */
class TimelineSelectionInspector(
    private val textContentRect: (TextClip, Int, Int, Boolean) -> FloatArray? = { _, _, _, _ -> null },
) {

    /** True when the project has anything the preview can render as video. */
    fun hasVideo(project: EditorProject): Boolean =
        project.timeline.videoTracks.any { t ->
            t.clips.any { c ->
                project.mediaSources.videos.any { it.id == c.sourceRef } ||
                    project.mediaSources.images.any { it.id == c.sourceRef }
            }
        } || project.timeline.overlayTracks.any { it.clips.isNotEmpty() }

    /**
     * P2.11: true when the project has ANY clip content on ANY track (video/image/overlay,
     * audio, text, subtitle) — "a project is loaded with something to edit/export". Distinct
     * from [hasVideo] (preview-renderable video): deleting the LAST video clip must not hide
     * the audio/text tracks or lock out a WAV (audio-only) export behind "no video yet".
     */
    fun hasTextContent(project: EditorProject): Boolean =
        project.timeline.textTracks.any { t -> !t.hidden && t.clips.any { it.enabled } } ||
            project.timeline.subtitleTracks.any { t -> !t.hidden && t.clips.any { it.enabled } }

    fun hasContent(project: EditorProject): Boolean =
        hasVideo(project) ||
            hasTextContent(project) ||
            project.timeline.audioTracks.any { it.clips.isNotEmpty() } ||
            project.timeline.textTracks.any { it.clips.isNotEmpty() } ||
            project.timeline.subtitleTracks.any { it.clips.isNotEmpty() } ||
            project.timeline.videoTracks.any { it.clips.isNotEmpty() }

    /** Text/subtitle visible at [pos] (drawn over the preview). */
    fun activeTextsAt(project: EditorProject?, pos: Long): List<ActiveText> {
        if (project == null) return emptyList()
        fun collect(tracks: List<Track>, subtitle: Boolean): List<ActiveText> =
            tracks.filter { !it.hidden }
                .flatMap { it.clips }
                .filterIsInstance<TextClip>()
                .filter { it.enabled && pos >= it.timelineStartUs && pos < it.timelineStartUs + it.durationOnTimelineUs }
                .map { ActiveText(it.id, it.text, it.style, subtitle) }
        return collect(project.timeline.textTracks, false) + collect(project.timeline.subtitleTracks, true)
    }

    /** The timeline lanes (video, overlay, audio, text, subtitle — in order). */
    fun trackLanes(project: EditorProject): List<TrackLane> = buildList {
        project.timeline.videoTracks.forEach { add(TrackLane(it.id, it.name, "video", locked = it.locked, hidden = it.hidden)) }
        project.timeline.overlayTracks.forEach { add(TrackLane(it.id, it.name, "overlay", locked = it.locked, hidden = it.hidden)) }
        project.timeline.audioTracks.forEach { add(TrackLane(it.id, it.name, "audio", it.muted, it.locked, it.hidden)) }
        project.timeline.textTracks.forEach { add(TrackLane(it.id, it.name, "text", locked = it.locked, hidden = it.hidden)) }
        project.timeline.subtitleTracks.forEach { add(TrackLane(it.id, it.name, "subtitle", locked = it.locked, hidden = it.hidden)) }
    }

    /** Keyframe times CLIP-LOCAL — the clip's own transform keyframes plus the intensity
     *  keyframes of every effect on it (both are drawn as diamonds on the timeline clip). */
    private fun clipKeyframeTimes(project: EditorProject, c: Clip): List<Long> = buildList {
        app.clipforge.core.model.animation.ClipKeyframes.of(c).forEach { add(it.timeUs) }
        project.effects.filter { it.id in c.effectIds }.forEach { fx ->
            fx.keyframes.forEach { add(it.timeUs) }
        }
    }.sorted()

    private fun clipVolume(c: Clip): Double = when (c) {
        is VideoClip -> c.volume ?: 1.0
        is AudioClip -> c.volume
        else -> 1.0
    }

    /** Only the kinds the timeline visualizes need the URI. */
    private fun clipSourceUri(project: EditorProject, c: Clip, kind: String): String? = when (kind) {
        "video" -> project.mediaSources.videos.firstOrNull { it.id == c.sourceRef }?.uri
        // Detached audio (DetachAudioCommand) keeps the VIDEO source id as its sourceRef, so look in
        // both lists — otherwise the detached lane had no waveform at all.
        "audio" -> project.mediaSources.audio.firstOrNull { it.id == c.sourceRef }?.uri
            ?: project.mediaSources.videos.firstOrNull { it.id == c.sourceRef }?.uri
        // Stills and logos/watermarks get a thumbnail too.
        "image", "overlay" -> project.mediaSources.images.firstOrNull { it.id == c.sourceRef }?.uri
        else -> null
    }

    /** M23: remaining source after the out-point bounds the end-handle drag. */
    private fun clipSourceRemainingUs(project: EditorProject, c: Clip, kind: String): Long = when (kind) {
        "video" -> project.mediaSources.videos.firstOrNull { it.id == c.sourceRef }?.durationUs
            ?.let { (it - c.sourceOutUs).coerceAtLeast(0L) } ?: Long.MAX_VALUE
        "audio" -> (project.mediaSources.audio.firstOrNull { it.id == c.sourceRef }?.durationUs
            ?: project.mediaSources.videos.firstOrNull { it.id == c.sourceRef }?.durationUs)
            ?.let { (it - c.sourceOutUs).coerceAtLeast(0L) } ?: Long.MAX_VALUE
        else -> Long.MAX_VALUE
    }

    /** Full-file envelope duration (audio): decode ONCE per source, slice per trim. */
    private fun clipFullSourceDurationUs(project: EditorProject, c: Clip, kind: String): Long =
        if (kind == "audio") {
            project.mediaSources.audio.firstOrNull { it.id == c.sourceRef }?.durationUs
                ?: project.mediaSources.videos.firstOrNull { it.id == c.sourceRef }?.durationUs
                ?: 0L
        } else {
            0L
        }

    /** One rendered timeline clip entry for [c] of [kind] with display [label]. */
    private fun clipUiOf(
        project: EditorProject,
        c: Clip,
        kind: String,
        label: String,
        selectedId: String?,
    ): ClipUi = ClipUi(
        id = c.id, trackId = c.trackId, label = label,
        timelineStartUs = c.timelineStartUs,
        durationUs = c.durationOnTimelineUs,
        kind = kind, selected = c.id == selectedId,
        enabled = c.enabled,
        volume = clipVolume(c),
        speed = c.speed,
        fadeInUs = (c as? AudioClip)?.fadeInUs ?: 0L,
        fadeOutUs = (c as? AudioClip)?.fadeOutUs ?: 0L,
        fadeShape = (c as? AudioClip)?.fadeShape,
        clipMuted = (c as? AudioClip)?.muted ?: false,
        text = (c as? TextClip)?.text,
        textStyle = (c as? TextClip)?.style,
        textAnimation = (c as? TextClip)?.let { app.clipforge.core.model.animation.TextAnimation.decode(it) },
        sourceUri = clipSourceUri(project, c, kind),
        sourceInUs = c.sourceInUs,
        sourceDurationUs = c.sourceOutUs - c.sourceInUs,
        sourceRemainingUs = clipSourceRemainingUs(project, c, kind),
        fullSourceDurationUs = clipFullSourceDurationUs(project, c, kind),
        keyframeTimesUs = clipKeyframeTimes(project, c),
        hasTransitionIn = c.transitionInId != null,
        hasTransitionOut = c.transitionOutId != null,
        effectCount = c.effectIds.size,
    )

    /** Every clip as rendered on the timeline (id, label, placement, selection). */
    fun clipUis(project: EditorProject, selectedId: String?): List<ClipUi> = buildList {
        fun addClip(c: Clip, kind: String, label: String) {
            add(clipUiOf(project, c, kind, label, selectedId))
        }
        project.timeline.videoTracks.forEach { t ->
            t.clips.forEach { c ->
                // A video-track clip may reference a VIDEO or an IMAGE source
                // (AddImageClipCommand places stills on "track-1").
                val imageLabel = project.mediaSources.images
                    .firstOrNull { it.id == c.sourceRef }?.displayName
                val kind = if (imageLabel != null) "image" else "video"
                val label = imageLabel
                    ?: project.mediaSources.videos
                        .firstOrNull { it.id == c.sourceRef }?.displayName ?: "clip"
                addClip(c, kind, label)
            }
        }
        // Overlay clips (logos/watermarks) — selectable, draggable, deletable like every other clip.
        project.timeline.overlayTracks.forEach { t ->
            t.clips.forEach { c ->
                addClip(
                    c, "overlay",
                    project.mediaSources.images
                        .firstOrNull { it.id == c.sourceRef }?.displayName ?: "overlay",
                )
            }
        }
        project.timeline.audioTracks.forEach { t ->
            t.clips.forEach { c ->
                addClip(c, "audio", project.mediaSources.audio
                    .firstOrNull { it.id == c.sourceRef }?.displayName
                    ?: project.mediaSources.videos
                        .firstOrNull { it.id == c.sourceRef }?.displayName
                    ?: "audio")
            }
        }
        project.timeline.textTracks.forEach { t ->
            t.clips.forEach { c -> addClip(c, "text", (c as? TextClip)?.text?.take(20) ?: "text") }
        }
        project.timeline.subtitleTracks.forEach { t ->
            t.clips.forEach { c -> addClip(c, "subtitle", (c as? TextClip)?.text?.take(20) ?: "sub") }
        }
    }

    /**
     * All cues on the (first) subtitle track, for the Subtitles panel — sorted by start; null
     * project (no session) yields none.
     */
    fun subtitleCues(project: EditorProject?): List<SubtitleCueUi> {
        if (project == null) return emptyList()
        return project.timeline.subtitleTracks.firstOrNull()?.clips
            ?.filterIsInstance<TextClip>()
            ?.sortedBy { it.timelineStartUs }
            ?.map {
                SubtitleCueUi(
                    id = it.id, text = it.text, startUs = it.timelineStartUs,
                    durationUs = it.sourceOutUs - it.sourceInUs, style = it.style,
                )
            } ?: emptyList()
    }

    /**
     * The selected clip's effect stack for the Effects panel: each entry carries the live
     * parameter values and the schema's min/max/display name so the panel can build sliders
     * without knowing engine details.
     */
    fun effectUis(project: EditorProject, sel: Clip): List<EffectUi> {
        // WP2: chain order follows the CLIP's effectIds order (single source of truth). VIDEO
        // effects only: audio effects on the same clip belong to the audio section.
        val videoSchema = app.clipforge.core.model.feature.EffectParameterSchema
        return project.effectsInClipOrder(sel).filter { videoSchema.isKnown(it.typeId) }.map { fx ->
            val spec = videoSchema.specFor(fx.typeId)
            val label = spec?.displayName
                ?: app.clipforge.core.model.feature.FeatureRegistry.get(fx.typeId)?.displayName
                ?: fx.typeId.removePrefix("effect.")
            EffectUi(
                id = fx.id, typeId = fx.typeId, label = label, enabled = fx.enabled,
                params = (spec?.params ?: emptyList()).map { p ->
                    EffectUi.ParamUi(
                        key = p.key, label = p.displayName,
                        value = fx.parameters[p.key] ?: p.default,
                        min = p.min, max = p.max,
                    )
                },
            )
        }
    }

    /**
     * The selected clip's AUDIO effect stack for the audio section (same shape as [effectUis]):
     * clip order, live values and the audio schema's ranges / display names. Audio effects only.
     */
    fun audioEffectUis(project: EditorProject, sel: Clip): List<EffectUi> {
        val schema = app.clipforge.core.model.audio.AudioEffectSchema
        return project.effectsInClipOrder(sel).filter { schema.isKnown(it.typeId) }.map { fx ->
            val spec = schema.specFor(fx.typeId)
            EffectUi(
                id = fx.id, typeId = fx.typeId, label = spec?.displayName ?: fx.typeId,
                enabled = fx.enabled,
                params = (spec?.params ?: emptyList()).map { p ->
                    EffectUi.ParamUi(
                        key = p.key, label = p.displayName,
                        value = schema.paramOf(fx, p.key) ?: p.default,
                        min = p.min, max = p.max,
                    )
                },
            )
        }
    }

    /**
     * The selected clip's transform SAMPLED at [posUs] + the layer's rendered aspect (source w/h,
     * EXIF rotation applied) — the state the on-canvas PiP overlay is drawn from.
     */
    fun transformUiFor(
        project: EditorProject?,
        clipId: String?,
        posUs: Long,
    ): TransformUi? =
        app.clipforge.feature.editor.transformUiFor(project, clipId, posUs, textContentRect)

    /** Value equality for [TransformUi] (see [transformUiEquals]). */
    fun transformUiEquals(
        a: TransformUi?,
        b: TransformUi?,
    ): Boolean = app.clipforge.feature.editor.transformUiEquals(a, b)

    /**
     * Clip lookup across every track kind, in the order the ViewModel's own lookup used: video,
     * overlay, audio, text, subtitle.
     */
    fun findClip(project: EditorProject, clipId: String): Clip? =
        sequenceOf(project.timeline.videoTracks, project.timeline.overlayTracks,
            project.timeline.audioTracks, project.timeline.textTracks,
            project.timeline.subtitleTracks)
            .flatten().flatMap { it.clips }.firstOrNull { it.id == clipId }

    // Selection queries — pure projections of (project, selection, position)

    /** The selected clip's STATIC transform (fallback + keyframe reset base). */
    fun transformOf(clip: Clip?): app.clipforge.core.model.project.Transform? = clip?.transform

    /**
     * The transform SAMPLED at [posUs]: keyframed properties evaluate at the playhead, the rest
     * fall back to the static transform. The panel sliders start from these values.
     */
    fun sampledTransform(clip: Clip?, posUs: Long): app.clipforge.core.model.project.Transform? {
        // Only video / still clips and PiP images carry transform keyframes (ClipKeyframes); every
        // other clip type is static and comes back as stored.
        if (!app.clipforge.core.model.animation.ClipKeyframes.supports(clip)) return transformOf(clip)
        val animated = requireNotNull(clip)
        val localUs = (posUs - animated.timelineStartUs)
            .coerceIn(0L, animated.durationOnTimelineUs)
        val s = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(
            app.clipforge.core.model.animation.ClipKeyframes.of(animated), animated.transform, localUs,
        )
        return animated.transform.copy(
            positionX = s.positionX.toFloat(),
            positionY = s.positionY.toFloat(),
            scale = s.scale.toFloat(),
            rotationDegrees = s.rotationDegrees.toFloat(),
            opacity = s.opacity.toFloat(),
            fitMode = animated.transform.fitMode,
            cornerRadius = animated.transform.cornerRadius,
        )
    }

    /** Keyframes of the selected clip, time-sorted. */
    fun keyframesOf(clip: Clip?): List<app.clipforge.core.model.project.Keyframe> =
        app.clipforge.core.model.animation.ClipKeyframes.of(clip).sortedBy { it.timeUs }

    /** Intensity keyframes of one effect instance, time-sorted. */
    fun effectKeyframes(
        project: EditorProject?,
        effectInstanceId: String,
    ): List<app.clipforge.core.model.project.Keyframe> =
        project?.effects?.firstOrNull { it.id == effectInstanceId }?.keyframes.orEmpty()
            .sortedBy { it.timeUs }

    /** The transition set on the selected clip (out, else in). */
    fun selectedTransition(
        project: EditorProject?,
        selectedId: String?,
    ): app.clipforge.core.model.project.TransitionInstance? {
        val p = project ?: return null
        val sel = selectedId?.let { findClip(p, it) } ?: return null
        val id = sel.transitionOutId ?: sel.transitionInId ?: return null
        return p.transitions.firstOrNull { it.id == id }
    }

    /** The selected clip's current blend mode (for the tool panel's state). */
    fun blendModeOf(clip: Clip?): app.clipforge.core.model.rendering.BlendModes.BlendMode? {
        val videoClip = clip as? VideoClip ?: return null
        val name = (videoClip.extras["blendMode"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: return null
        return app.clipforge.core.model.rendering.BlendModes.BlendMode.entries.firstOrNull {
            it.name.equals(name, ignoreCase = true)
        }
    }

    /** All sources imported into this project, for reuse without re-import. */
    fun mediaBin(project: EditorProject?): List<MediaBinEntry> {
        if (project == null) return emptyList()
        return project.mediaSources.videos.map {
            MediaBinEntry(
                it.id, it.displayName, "video", it.uri,
                width = it.width, height = it.height, durationUs = it.durationUs,
            )
        } + project.mediaSources.images.map {
            MediaBinEntry(
                it.id, it.displayName, "image", it.uri,
                width = it.width, height = it.height,
            )
        } + project.mediaSources.audio.map {
            MediaBinEntry(
                it.id, it.displayName, "audio", it.uri,
                durationUs = it.durationUs,
            )
        }
    }

    /** Serializes the first subtitle track to SRT/VTT text (null = no cues). */
    fun subtitlesAsText(
        project: EditorProject?,
        format: app.clipforge.core.model.subtitles.SubtitleWriter.Format,
    ): String? {
        val cues = subtitleCues(project)
        if (cues.isEmpty()) return null
        return app.clipforge.core.model.subtitles.SubtitleWriter.write(
            cues.map {
                app.clipforge.core.model.subtitles.SubtitleParser.Cue(it.startUs, it.startUs + it.durationUs, it.text)
            },
            format,
        )
    }

    /**
     * Default parameters for a new effect instance, from the ONE parameter schema. Sensible
     * non-zero starting values per type so a freshly added effect is actually visible in the
     * preview.
     */
    fun defaultParamsFor(typeId: String): Map<String, Double> {
        // Audio effects start at their schema defaults (intensity 1 = full strength when added).
        if (app.clipforge.core.model.audio.AudioEffectSchema.isKnown(typeId)) {
            return app.clipforge.core.model.audio.AudioEffectSchema.defaultsFor(typeId)
        }
        val defaults = app.clipforge.core.model.feature.EffectParameterSchema.defaultsFor(typeId)
        // A visible starting intensity (the schema default of 0 would look
        // like "nothing happened"); users adjust from here.
        val category = app.clipforge.core.model.feature.EffectParameterSchema.categoryOf(typeId)
        val starter = when {
            typeId == "effect.blur" || typeId == "effect.sharpen" -> 0.15
            typeId == "effect.vignette" -> 0.3
            typeId == "effect.colorgrade" -> 0.25
            // A look is meant to be seen at full strength; texture and geometry effects need
            // more than the color controls before they read on the preview.
            category == app.clipforge.core.model.feature.EffectParameterSchema.Category.LOOK -> 1.0
            category == app.clipforge.core.model.feature.EffectParameterSchema.Category.STYLIZE -> 0.35
            category == app.clipforge.core.model.feature.EffectParameterSchema.Category.DISTORT -> 0.35
            // Time-animated and light effects read best a little stronger than plain color controls.
            category == app.clipforge.core.model.feature.EffectParameterSchema.Category.RETRO -> 0.5
            category == app.clipforge.core.model.feature.EffectParameterSchema.Category.LIGHT -> 0.3
            else -> 0.2
        }
        // The starter must sit inside the parameter's own range (an effect with a narrower
        // intensity range than the category starter would otherwise open with an out-of-range value).
        val intensitySpec = app.clipforge.core.model.feature.EffectParameterSchema.specFor(typeId)
            ?.params?.firstOrNull { it.key == "intensity" }
        return if (intensitySpec != null) {
            defaults + ("intensity" to starter.coerceIn(intensitySpec.min, intensitySpec.max))
        } else {
            defaults
        }
    }
}

// The PURE projection behind UiState.selectedTransformUi.

/**
 * The selected clip's transform SAMPLED at [posUs] + the layer's rendered aspect (source w/h,
 * EXIF rotation applied) — the state the on-canvas PiP overlay is drawn from.
 */
internal fun transformUiFor(
    project: EditorProject?,
    clipId: String?,
    posUs: Long,
    textContentRect: (TextClip, Int, Int, Boolean) -> FloatArray? = { _, _, _, _ -> null },
): TransformUi? {
    val id = clipId ?: return null
    val project = project ?: return null
    val clip = findClipInProject(project, id) ?: return null
    // Only visual layers have on-canvas handles (audio has none).
    if (clip is AudioClip) return null
    if (!clip.enabled) return null
    val localUs = (posUs - clip.timelineStartUs)
        .coerceIn(0L, clip.durationOnTimelineUs)
    val s = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(
        app.clipforge.core.model.animation.ClipKeyframes.of(clip), clip.transform, localUs,
    )
    val src = when (clip) {
        // P2.8: still-image clips are VideoClips whose sourceRef lives in images — search BOTH
        // source lists so the PiP handles report the image's real aspect (a still-image clip
        // used to fall through to aspect = 1f, drawing a wrongly-proportioned selection box).
        is VideoClip ->
            project.mediaSources.videos.firstOrNull { it.id == clip.sourceRef }
                ?: project.mediaSources.images.firstOrNull { it.id == clip.sourceRef }
        is OverlayClip ->
            project.mediaSources.images.firstOrNull { it.id == clip.sourceRef }
        else -> null
    }
    val aspect = when {
        src is VideoSource && (src.rotationDegrees == 90 || src.rotationDegrees == 270) ->
            src.height.toFloat() / src.width.toFloat()
        src is VideoSource && src.width > 0 -> src.width.toFloat() / src.height.toFloat()
        src is ImageSource && src.width > 0 ->
            src.width.toFloat() / src.height.toFloat()
        clip is TextClip ->
            // Text bitmaps fill the CANVAS aspect (RenderScene.sourceAspectFor).
            if (project.canvas.height > 0) project.canvas.width.toFloat() / project.canvas.height else 1f
        else -> 1f
    }
    val t = clip.transform
    val croppedAspect = aspect * (t.cropRight - t.cropLeft) / (t.cropBottom - t.cropTop)
    // Text bounds need the real canvas dimensions and whether the clip is a SUBTITLE cue
    // (bottom-anchored) — measureBounds defaulted to a 720×720 square, so selection boxes
    // wrapped for a square canvas on 16:9 / 9:16 projects.
    val isSubtitle = project.timeline.subtitleTracks.flatMap { it.clips }.any { it.id == clip.id }
    val contentRect = (clip as? TextClip)?.let { tc ->
        textContentRect(tc, project.canvas.width, project.canvas.height, isSubtitle)
    }
    return TransformUi(
        positionX = s.positionX.toFloat(),
        // Top-down canvas space, the SAME convention as RenderScene.fitRect
        // (positionY = 0 is the canvas TOP; PipHandleGeometry consumes it).
        positionY = s.positionY.toFloat(),
        scale = s.scale.toFloat(),
        rotationDegrees = s.rotationDegrees.toFloat(),
        opacity = s.opacity.toFloat(),
        cornerRadius = clip.transform.cornerRadius,
        fitMode = clip.transform.fitMode,
        sourceAspect = croppedAspect,
        contentRect = contentRect,
        isText = clip is TextClip,
    )
}

/**
 * Value equality for [TransformUi] (its FloatArray field defeats the
 * data-class equals).
 */
internal fun transformUiEquals(a: TransformUi?, b: TransformUi?): Boolean {
    if (a == null || b == null) return a === b
    if (a.positionX != b.positionX || a.positionY != b.positionY ||
        a.scale != b.scale || a.rotationDegrees != b.rotationDegrees ||
        a.opacity != b.opacity || a.cornerRadius != b.cornerRadius ||
        a.fitMode != b.fitMode || a.sourceAspect != b.sourceAspect || a.isText != b.isText
    ) return false
    val ra = a.contentRect ?: return b.contentRect == null
    val rb = b.contentRect ?: return false
    return ra.contentEquals(rb)
}

/** Clip lookup across every track kind (video/overlay first — visual layers). */
internal fun findClipInProject(project: EditorProject, clipId: String): Clip? =
    project.timeline.videoTracks.flatMap { it.clips }.firstOrNull { it.id == clipId }
        ?: project.timeline.overlayTracks.flatMap { it.clips }.firstOrNull { it.id == clipId }
        ?: project.timeline.textTracks.flatMap { it.clips }.firstOrNull { it.id == clipId }
        ?: project.timeline.subtitleTracks.flatMap { it.clips }.firstOrNull { it.id == clipId }
        ?: project.timeline.audioTracks.flatMap { it.clips }.firstOrNull { it.id == clipId }
