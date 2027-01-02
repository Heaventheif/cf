package app.clipforge.media.rendering

import kotlinx.serialization.json.contentOrNull
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.BackgroundRemoval
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks
import app.clipforge.core.model.rendering.TransientOverride

/**
 * RenderScene (P4 §4.1): the UNIFIED scene description consumed by BOTH preview and export —
 * one layer plan, one z-order, one transform evaluation (plan: "the preview must not create
 * ordering or transform rules different from export").
 */
object RenderScene {

    /** A resolved, draw-ready layer: geometry + sampling already done. */
    data class Layer(
        val clipId: String,
        val kind: app.clipforge.media.rendering.CompositionEngine.Layer.Kind,
        val z: Int,
        /** Normalized canvas rect the layer occupies AFTER fit (see [fitRect]). */
        val rect: Rect,
        /** Sampled transform: base transform + keyframes at timeUs. */
        val transform: KeyframeEvaluator.TransformSample,
        /** Source texture crop (normalized, 0..1). */
        val cropLeft: Float = 0f,
        val cropTop: Float = 0f,
        val cropRight: Float = 1f,
        val cropBottom: Float = 1f,
        val blend: BlendModes.BlendMode = BlendModes.BlendMode.NORMAL,
        /** Present when the layer has a mask (null = unmasked). */
        val mask: Masks.Mask? = null,
        /** Chroma key settings for this layer (null = no keying). */
        val chromaKey: ChromaKey.Settings? = null,
        /** Background removal (subject cutout) settings for this layer (null = no cutout). */
        val backgroundRemoval: BackgroundRemoval.Settings? = null,
        /** Effect chain applied to this layer (plan §4.3). */
        val effects: List<EffectInstance> = emptyList(),
        /** The imported 3D LUT of this layer's `effect.lut` (the clip's extras "lut"), or null. */
        val lutId: String? = null,
        /** Preview-only chroma-key view (KeyerView); the export always renders the result. */
        val keyerView: String = app.clipforge.core.model.rendering.KeyerView.RESULT,
        /**
         * Transition state at timeUs (null = none active): visibility factor for this clip and, for
         * spatial transitions, the extra offset/scale already resolved by [Transitions] — the renderer
         * applies them the same way for preview and export.
         */
        val transition: TransitionState? = null,
        /** Clip-local time of this layer at the sampled instant (microseconds): the clock of animated effects. */
        val localTimeUs: Long = 0L,
        /** Typewriter text animation: the fraction of leading characters to draw (null = whole text). */
        val textVisibleFraction: Double? = null,
    )

    /** Resolved transition influence on a layer at one instant. */
    data class TransitionState(
        /** 0..1 visibility multiplier from fade/dissolve/cinematic. */
        val visibility: Double,
        /** Normalized horizontal slide offset (Slide): −1..1. */
        val spatialOffsetX: Double = 0.0,
        /** Extra scale from Zoom: ≥ 1. */
        val scale: Double = 1.0,
        /**
         * Wipe edge reveal: the normalized x (0..1) up to which the layer is visible, driven by the
         * transition progress. −1 = disabled.
         */
        val wipeEdge: Double = -1.0,
        /** True when the wipe HIDES the layer as the edge advances (outgoing). */
        val wipeOutgoing: Boolean = false,
        /** Vertical slide offset in normalized canvas units (push up / whip). */
        val spatialOffsetY: Double = 0.0,
        /** Extra rotation of the layer during the transition (camera roll, zoom rotate). */
        val rotationDegrees: Double = 0.0,
        /** Coverage shape the layer reveals / hides through (NONE = alpha or motion only). */
        val shape: app.clipforge.core.model.transition.TransitionCatalog.Shape =
            app.clipforge.core.model.transition.TransitionCatalog.Shape.NONE,
        val shapeCells: Float = 0f,
        val shapeAngleDeg: Float = 0f,
        val shapeFeather: Float = 0.02f,
        /** True when the shape HIDES the layer as the progress advances (the outgoing clip). */
        val shapeOutgoing: Boolean = false,
        /** True when the shape reveals from the edges inward (iris open). */
        val shapeReverse: Boolean = false,
        val shapeProgress: Double = 0.0,
        /** Horizontal squeeze of the layer (card flip); 1 = normal width. */
        val scaleX: Double = 1.0,
        /** Card-flip shading 0..1 (0 = none). */
        val shade: Double = 0.0,
        /** Additive tint that peaks mid-transition (flash, light leak); null = none. */
        val tintColor: Int? = null,
        val tintAmount: Double = 0.0,
    )

    /** Normalized rect on the canvas. */
    data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    /**
     * Resolves the layers active at [timeUs] from the project, sampling keyframes at that instant.
     * Null (the default — every export call) leaves the scene bit-identical: the export never sees
     * transient state.
     *
     * ONE clip-index map is built per call and threaded through the private lookups —
     * the per-layer flatMap+firstOrNull scans over all tracks (O(clips × tracks) per FRAME on the
     * render thread) are gone.
     */
    fun buildAt(
        project: EditorProject,
        timeUs: Long,
        override: TransientOverride? = null,
    ): List<Layer> {
        val clipsById = buildClipIndex(project)
        return CompositionEngine.layersAt(project, timeUs).map { layer ->
            val ov = override?.takeIf { it.clipId == layer.clipId }
            val base = layer.transform
            // Live drag: the override transform IS the truth for the dragged clip — it replaces the
            // keyframed sample while the finger is down; keyframes resume on commit/cancel.
            val sampled = ov?.transform?.let(::staticSample)
                ?: KeyframeEvaluator.sampleTransform(
                    keyframes = layer.keyframes,
                    base = base,
                    timeUs = timeUs - layer.timelineStartUs,
                )
            val clip = clipsById[layer.clipId]
            // TEXT/SUBTITLE clips carry fadeInUs/fadeOutUs — modulate the sampled opacity by the SAME
            // shared envelope the audio mixdown uses (VolumeGainCurve: linear 0→1 in, 1→0 out), so the GL
            // preview and export fade captions identically.
            val fadeMultiplier = when {
                (layer.kind == CompositionEngine.Layer.Kind.TEXT ||
                    layer.kind == CompositionEngine.Layer.Kind.SUBTITLE) &&
                    clip is app.clipforge.core.model.project.TextClip &&
                    (clip.fadeInUs > 0L || clip.fadeOutUs > 0L) ->
                    app.clipforge.media.audio.VolumeGainCurve.gainAt(
                        relUs = (timeUs - layer.timelineStartUs).coerceIn(0L, layer.durationUs.coerceAtLeast(1L)).toDouble(),
                        durationUs = layer.durationUs.coerceAtLeast(1L),
                        volume = 1.0,
                        fadeInUs = clip.fadeInUs,
                        fadeOutUs = clip.fadeOutUs,
                        volumeKeyframes = null,
                    )
                else -> 1.0
            }
            val faded = if (fadeMultiplier < 1.0) {
                sampled.copy(opacity = sampled.opacity * fadeMultiplier)
            } else sampled
            // Text animation (entrance / exit / loop): the SAME sample drives preview and export.
            val textAnimation = textAnimationSample(clip, layer, timeUs)
            val effectiveSampled = if (textAnimation == null) faded else faded.copy(
                positionX = faded.positionX + textAnimation.offsetX,
                positionY = faded.positionY + textAnimation.offsetY,
                scale = faded.scale * textAnimation.scale,
                rotationDegrees = faded.rotationDegrees + textAnimation.rotationDegrees,
                opacity = faded.opacity * textAnimation.opacity,
            )
            // P2.9 — FitMode.CROP: the destination rect covers the canvas CLAMPED INSIDE
            // (see fitRect), and the SOURCE window center-crops to the CANVAS aspect (the
            // drawn quad's pixel aspect after the clamp) — the sampled region matches the
            // target, no letterbox, no overflow. Composed with the engine's own layer crop
            // (intersection) when a pipeline stage already set one.
            val fitMode = (ov?.transform ?: base).fitMode
            val crop = ov?.transform ?: base
            val cropW = (crop.cropRight - crop.cropLeft).coerceIn(0.05f, 1f)
            val cropH = (crop.cropBottom - crop.cropTop).coerceIn(0.05f, 1f)
            val sourceAspect = sourceAspectFor(project, layer) * cropW / cropH
            val canvasAspect = canvasAspectOf(project)
            // The text animation (scale / offset) must reach the RECT too: fitRect used the plain
            // sample, so an entrance zoom or slide changed only the opacity, never the geometry.
            val fittedRect = fitRect(layer, effectiveSampled, fitMode, aspect = sourceAspect, canvasAspect = canvasAspect)
            val engineCrop = Rect(layer.cropLeft, layer.cropTop, layer.cropRight, layer.cropBottom)
            val userCrop = engineCrop intersect
                Rect(crop.cropLeft, crop.cropTop, crop.cropRight, crop.cropBottom)
            val cropWindow = if (fitMode == Transform.FitMode.CROP) {
                // The center crop is relative to the user's window.
                val c = cropWindowFor(sourceAspect, canvasAspect)
                val w = userCrop.right - userCrop.left
                val h = userCrop.bottom - userCrop.top
                Rect(
                    userCrop.left + c.left * w, userCrop.top + c.top * h,
                    userCrop.left + c.right * w, userCrop.top + c.bottom * h,
                )
            } else {
                userCrop
            }
            Layer(
                clipId = layer.clipId,
                kind = layer.kind,
                z = layer.z,
                rect = fittedRect,
                transform = effectiveSampled,
                cropLeft = if (crop.flipHorizontal) cropWindow.right else cropWindow.left,
                cropTop = cropWindow.top,
                cropRight = if (crop.flipHorizontal) cropWindow.left else cropWindow.right,
                cropBottom = cropWindow.bottom,
                blend = clip?.let { blendModeFor(it) } ?: BlendModes.BlendMode.NORMAL,
                mask = if (ov?.hasMask == true) ov.mask else clip?.let { maskFor(it) },
                effects = resolvedEffectsFor(project, clipsById, layer.clipId, timeUs, ov),
                lutId = clip?.let { lutIdFor(project, it) },
                transition = transitionState(project, clipsById, layer, timeUs, ov),
                localTimeUs = timeUs - layer.timelineStartUs,
                textVisibleFraction = textAnimation?.visibleFraction,
                chromaKey = if (ov?.hasChromaKey == true) ov.chromaKey else clip?.let { chromaKeyFor(it) },
                keyerView = app.clipforge.core.model.rendering.KeyerView.orResult(ov?.keyerView),
                backgroundRemoval = if (ov?.hasBackgroundRemoval == true) {
                    ov.backgroundRemoval
                } else {
                    clip?.let { backgroundRemovalFor(it) }
                },
            )
        }
    }

    /** The intersection of two normalized windows; a degenerate result keeps the FULL extent. */
    private infix fun Rect.intersect(other: Rect): Rect {
        val loX = maxOf(left, other.left)
        val hiX = minOf(right, other.right)
        val loY = maxOf(top, other.top)
        val hiY = minOf(bottom, other.bottom)
        return if (hiX > loX && hiY > loY) Rect(loX, loY, hiX, hiY) else Rect(0f, 0f, 1f, 1f)
    }

    /**
     * ONE clip-id → clip map per buildAt call: every layer lookup (blend/mask/chroma/effects/
     * transition) is O(1) instead of a flatMap+firstOrNull scan over all tracks.
     */
    private fun buildClipIndex(project: EditorProject): Map<String, Clip> {
        val timeline = project.timeline
        val n = timeline.videoTracks.sumOf { it.clips.size } +
            timeline.overlayTracks.sumOf { it.clips.size } +
            timeline.textTracks.sumOf { it.clips.size } +
            timeline.subtitleTracks.sumOf { it.clips.size } +
            timeline.audioTracks.sumOf { it.clips.size }
        val map = HashMap<String, Clip>(n * 2 + 8)
        timeline.videoTracks.forEach { it.clips.forEach { map[it.id] = it } }
        timeline.overlayTracks.forEach { it.clips.forEach { map[it.id] = it } }
        timeline.textTracks.forEach { it.clips.forEach { map[it.id] = it } }
        timeline.subtitleTracks.forEach { it.clips.forEach { map[it.id] = it } }
        timeline.audioTracks.forEach { it.clips.forEach { map[it.id] = it } }
        return map
    }

    /** Motions whose clips never overlap: no alpha curve, the picture slides / rolls in full. */
    private val SPATIAL_ONLY_MOTIONS = setOf(
        app.clipforge.core.model.transition.TransitionCatalog.Motion.SLIDE,
        app.clipforge.core.model.transition.TransitionCatalog.Motion.PUSH,
        app.clipforge.core.model.transition.TransitionCatalog.Motion.PUSH_UP,
        app.clipforge.core.model.transition.TransitionCatalog.Motion.ROLL,
    )

    /**
     * The LUT named by the clip's extras, only while the clip carries the LUT effect and the name
     * is a plain stored-LUT id: the id becomes part of a file path, so anything a path could use
     * (separators, `..`) is ignored rather than looked up.
     */
    private fun lutIdFor(project: EditorProject, clip: Clip): String? {
        if (effectsFor(project, clip).none { it.enabled && it.typeId == "effect.lut" }) return null
        val id = (clip.extras[app.clipforge.core.model.command.SetClipLutCommand.EXTRA_KEY]
                as? kotlinx.serialization.json.JsonPrimitive)
            ?.contentOrNull
            ?: return null
        return id.takeIf { app.clipforge.core.model.command.SetClipLutCommand.isStoredLutId(it) }
    }

    /** The text clip's animation sample at [timeUs], or null when it has no active animation. */
    private fun textAnimationSample(
        clip: Clip?,
        layer: CompositionEngine.Layer,
        timeUs: Long,
    ): app.clipforge.core.model.animation.TextAnimation.Sample? {
        val textClip = clip as? app.clipforge.core.model.project.TextClip ?: return null
        if (layer.kind != CompositionEngine.Layer.Kind.TEXT && layer.kind != CompositionEngine.Layer.Kind.SUBTITLE) return null
        val settings = app.clipforge.core.model.animation.TextAnimation.decode(textClip) ?: return null
        if (!app.clipforge.core.model.animation.TextAnimation.isActive(settings)) return null
        return app.clipforge.core.model.animation.TextAnimationSampler.sampleAt(
            settings, timeUs - layer.timelineStartUs, layer.durationUs,
        )
    }

    /** A [KeyframeEvaluator.TransformSample] carrying STATIC transform values (no keyframes). */
    private fun staticSample(t: Transform): KeyframeEvaluator.TransformSample =
        KeyframeEvaluator.TransformSample(
            positionX = t.positionX.toDouble(),
            positionY = t.positionY.toDouble(),
            scale = t.scale.toDouble(),
            rotationDegrees = t.rotationDegrees.toDouble(),
            opacity = t.opacity.toDouble(),
            cornerRadius = t.cornerRadius.toDouble(),
        )

    /** The project canvas aspect (width/height); 16:9 when malformed. */
    fun canvasAspectOf(project: EditorProject): Double =
        if (project.canvas.height > 0) project.canvas.width.toDouble() / project.canvas.height
        else 16.0 / 9.0

    /**
     * The layer's OWN media aspect: real source dimensions — rotation included for videos (a 90°
     * portrait phone clip has 9:16 content in a 16:9 track buffer).
     */
    private fun sourceAspectFor(project: EditorProject, layer: CompositionEngine.Layer): Double {
        val ref = layer.sourceRef ?: return canvasAspectOf(project)
        return when (layer.kind) {
            CompositionEngine.Layer.Kind.VIDEO ->
                project.mediaSources.videos.firstOrNull { it.id == ref }?.let {
                    rotatedAspect(it.width, it.height, it.rotationDegrees)
                } ?: 16.0 / 9.0
            CompositionEngine.Layer.Kind.IMAGE, CompositionEngine.Layer.Kind.OVERLAY ->
                project.mediaSources.images.firstOrNull { it.id == ref }?.let {
                    rotatedAspect(it.width, it.height, 0)
                } ?: 16.0 / 9.0
            CompositionEngine.Layer.Kind.TEXT, CompositionEngine.Layer.Kind.SUBTITLE ->
                canvasAspectOf(project)
        }
    }

    private fun rotatedAspect(width: Int, height: Int, rotationDegrees: Int): Double {
        if (width <= 0 || height <= 0) return 16.0 / 9.0
        return if (rotationDegrees == 90 || rotationDegrees == 270)
            height.toDouble() / width else width.toDouble() / height
    }

    /** Effect chain attached to a clip (clip.effectIds → EffectInstance). */
    private fun effectsFor(project: EditorProject, clip: Clip): List<EffectInstance> =
        project.effectsInClipOrder(clip)

    /**
     * The layer's effect chain with keyframed intensities RESOLVED to the current instant: every
     * effect carrying EFFECT_INTENSITY keyframes gets its "intensity" parameter replaced by the
     * interpolated value at the clip-local time.
     */
    private fun resolvedEffectsFor(
        project: EditorProject,
        clipsById: Map<String, Clip>,
        clipId: String,
        timelineUs: Long,
        override: TransientOverride? = null,
    ): List<EffectInstance> {
        val clip = clipsById[clipId] ?: return emptyList()
        val localUs = timelineUs - clip.timelineStartUs
        // Local copy first: `override.effectParams` is a cross-module property — no smart cast.
        val draggedParams = override?.effectParams
        val draggedEffectId = override?.effectId
        return effectsFor(project, clip).map { fx ->
            // Keyframe sampling FIRST (when the effect carries EFFECT_INTENSITY keyframes)…
            val sampled =
                if (fx.keyframes.isEmpty()) fx
                else fx.copy(
                    parameters = fx.parameters + (
                        "intensity" to KeyframeEvaluator.evaluate(
                            fx.keyframes,
                            app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY,
                            localUs,
                            app.clipforge.core.model.feature.EffectParameterSchema.paramOf(fx, "intensity") ?: 0.0,
                        )
                        ),
                )
            // …THEN the live drag override REPLACES the dragged parameters (B13 fix: the
            // old order sampled keyframes AFTER applying the override, so dragging an
            // effect-keyframe intensity slider was completely blind — the sampled value
            // overwrote it every frame).
            if (draggedParams != null && fx.id == draggedEffectId) {
                sampled.copy(parameters = sampled.parameters +
                    draggedParams.mapValues { it.value.toDouble() })
            } else sampled
        }
    }

    /**
     * Chroma key settings for a clip, stored in the clip's extras map under "chromaKey" as a Json
     * object of the Settings fields (the editing tools write it there; the renderer reads it here
     * — same source for preview and export).
     */
    private fun chromaKeyFor(clip: Clip): ChromaKey.Settings? =
        // The decode moved to ChromaKey.decode (shared with the editor UI — the private copy here was
        // the only reader before).
        ChromaKey.decode(clip.extras["chromaKey"])

    /** Background-removal settings of a clip, from its extras (same source for preview and export). */
    private fun backgroundRemovalFor(clip: Clip): BackgroundRemoval.Settings? =
        BackgroundRemoval.decode(clip.extras[BackgroundRemoval.EXTRA_KEY])

    /**
     * The clip's blend mode, stored in extras under "blendMode" as a Json string ("MULTIPLY",
     * "SCREEN", …). NORMAL when absent/unknown.
     */
    private fun blendModeFor(clip: Clip): BlendModes.BlendMode {
        val name = (clip.extras["blendMode"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.content ?: return BlendModes.BlendMode.NORMAL
        return BlendModes.BlendMode.entries.firstOrNull {
            it.name.equals(name, ignoreCase = true)
        } ?: BlendModes.BlendMode.NORMAL
    }

    /**
     * The clip's mask, stored in extras under "mask" as a Json object {shape:
     * "RECTANGLE"|"ELLIPSE", centerX, centerY, halfWidth, halfHeight, feather, invert}. Null when
     * absent or malformed.
     */
    private fun maskFor(clip: Clip): Masks.Mask? =
        // The decode moved to Masks.decode (shared with the editor UI).
        Masks.decode(clip.extras["mask"])

    /**
     * Resolves the transition state for a clip at [timeUs]: fade/dissolve/ cinematic modulate
     * visibility; slide adds a spatial offset; zoom adds scale; wipe drives an edge reveal
     * ([TransitionState.wipeEdge]).
     */
    private fun transitionState(
        project: EditorProject,
        clipsById: Map<String, Clip>,
        layer: CompositionEngine.Layer,
        timeUs: Long,
        override: TransientOverride? = null,
    ): TransitionState? {
        val clip = clipsById[layer.clipId] ?: return null
        val boundaryIn = clip.timelineStartUs
        val boundaryOut = clip.timelineStartUs + clip.durationOnTimelineUs
        // Live duration drag (TransitionsPanel): the override REPLACES the duration of the
        // transition on the dragged edge for this frame; everything else (type, parameters)
        // still comes from the project.
        fun liveDuration(t: app.clipforge.core.model.project.TransitionInstance, isIncoming: Boolean) =
            override?.takeIf { it.clipId == clip.id && it.transitionDurationUs != null &&
                it.transitionIsIncoming == isIncoming }?.transitionDurationUs
        val incoming = project.transitions.firstOrNull { it.id == clip.transitionInId }
            ?.let { t -> liveDuration(t, true)?.let { t.copy(durationUs = it) } ?: t }
        val outgoing = project.transitions.firstOrNull { it.id == clip.transitionOutId }
            ?.let { t -> liveDuration(t, false)?.let { t.copy(durationUs = it) } ?: t }
        val incomingProgress = incoming?.let {
            app.clipforge.media.transition.Transitions.progressWithinClip(
                it, boundaryIn, boundaryOut, timeUs, incoming = true,
            )
        }
        val outgoingProgress = outgoing?.let {
            app.clipforge.media.transition.Transitions.progressWithinClip(
                it, boundaryIn, boundaryOut, timeUs, incoming = false,
            )
        }
        val transition: app.clipforge.core.model.project.TransitionInstance
        val progress: Double
        val isIn: Boolean
        when {
            incoming != null && incomingProgress != null -> {
                transition = incoming
                progress = incomingProgress
                isIn = true
            }
            outgoing != null && outgoingProgress != null -> {
                transition = outgoing
                progress = outgoingProgress
                isIn = false
            }
            else -> return null
        }
        val rawVisibility = if (isIn) progress else 1.0 - progress
        val typeId = transition.typeId
        // Catalog transitions (everything after the original seven): coverage shape, motion and
        // tint come from the one catalog definition; the shader mirrors the coverage math.
        val spec = app.clipforge.core.model.transition.TransitionCatalog.specFor(typeId)
        if (spec != null && !app.clipforge.core.model.transition.TransitionCatalog.isLegacy(typeId)) {
            val motion = app.clipforge.media.transition.Transitions.motionFor(typeId, progress, isIn)
            return TransitionState(
                // Purely spatial transitions keep both clips opaque (the clips do not overlap);
                // every other transition takes the catalog's alpha curve.
                visibility = if (spec.motion in SPATIAL_ONLY_MOTIONS) 1.0
                else app.clipforge.core.model.transition.TransitionVisibility.incoming(spec.visibility, rawVisibility),
                spatialOffsetX = motion.offsetX,
                spatialOffsetY = motion.offsetY,
                scale = motion.scale,
                rotationDegrees = motion.rotationDegrees,
                scaleX = motion.scaleX,
                shade = if (spec.motion == app.clipforge.core.model.transition.TransitionCatalog.Motion.FLIP) {
                    kotlin.math.sin(Math.PI * progress) * 0.8
                } else {
                    0.0
                },
                shape = spec.shape,
                shapeCells = spec.cells,
                shapeAngleDeg = spec.angleDeg,
                shapeFeather = spec.feather,
                shapeOutgoing = !isIn,
                shapeReverse = spec.reverse,
                shapeProgress = progress,
                tintColor = spec.tintArgb?.toInt(),
                tintAmount = app.clipforge.core.model.transition.TransitionShapes.tintAmountAt(progress, spec.tintAmount),
            )
        }
        return TransitionState(
            visibility = when (typeId) {
                "transition.fade", "transition.dissolve" -> rawVisibility
                "transition.blur", "transition.cinematic" -> app.clipforge.media.transition.Transitions
                    .transitionVisibility(typeId, rawVisibility)
                else -> 1.0
            },
            spatialOffsetX = if (isIn) {
                app.clipforge.media.transition.Transitions.spatialOffset(typeId, progress)
            } else {
                -app.clipforge.media.transition.Transitions.spatialOffset(typeId, 1.0 - progress)
            },
            scale = app.clipforge.media.transition.Transitions.zoomScale(typeId, progress),
            // Wipe: the edge position IS the reveal progress; incoming wipes
            // in from the left, outgoing wipes out to the right.
            wipeEdge = if (typeId == "transition.wipe") progress.coerceIn(0.0, 1.0) else -1.0,
            wipeOutgoing = typeId == "transition.wipe" && !isIn,
        )
    }

    /**
     * Destination rect for a layer on the normalized canvas after applying FIT / FILL / CROP and
     * the sampled scale. [canvasAspect] = the project canvas aspect (was hardcoded 16:9 before).
     */
    fun fitRect(
        layer: CompositionEngine.Layer,
        sampled: KeyframeEvaluator.TransformSample,
        fitMode: Transform.FitMode,
        aspect: Double = 16.0 / 9.0,
        canvasAspect: Double = 16.0 / 9.0,
    ): Rect {
        // The canvas is normalized to 1x1 but its PHYSICAL aspect is canvasAspect, so a layer drawn at
        // (w,h) has rendered aspect (w/h)·canvasAspect. Solve from the source aspect [aspect].
        var w: Double
        var h: Double
        when (fitMode) {
            Transform.FitMode.FIT -> {
                // Fit INSIDE: both sides ≤ 1 (letterbox on the free axis).
                if (aspect >= canvasAspect) { w = 1.0; h = canvasAspect / aspect } else { h = 1.0; w = aspect / canvasAspect }
            }
            Transform.FitMode.CROP -> {
                // P2.9: CROP covers the canvas like FILL (width/height solve to the SAME
                // cover numbers) but the destination rect is CLAMPED INSIDE the canvas — the
                // overflow is expressed through the SOURCE crop window instead (the drawn quad
                // samples only the center region whose aspect matches the target). The crop
                // itself is computed at the Layer construction site (cropWindowFor).
                if (aspect >= canvasAspect) { h = 1.0; w = aspect / canvasAspect } else { w = 1.0; h = canvasAspect / aspect }
                // Clamp the overflowing side back to 1: the rect always fits INSIDE.
                w = minOf(w, 1.0)
                h = minOf(h, 1.0)
            }
            Transform.FitMode.FILL -> {
                // Cover the canvas: one side = 1, the other overflows.
                if (aspect >= canvasAspect) { h = 1.0; w = aspect / canvasAspect } else { w = 1.0; h = canvasAspect / aspect }
            }
        }
        w *= sampled.scale
        h *= sampled.scale
        val cx = sampled.positionX
        val cy = sampled.positionY
        return Rect(
            left = (cx - w / 2).toFloat(),
            top = (cy - h / 2).toFloat(),
            right = (cx + w / 2).toFloat(),
            bottom = (cy + h / 2).toFloat(),
        )
    }

    /**
     * P2.9 — the SOURCE crop window for a `FitMode.CROP` layer: center-crops [sourceAspect]
     * down to [targetAspect] (the fitted destination's rendered aspect), returning the
     * normalized (left, top, right, bottom) texture window. The wider-than-target source
     * loses its side margins; the taller-than-target loses top/bottom. A source already at
     * the target aspect returns the full window. Returned values are clamped to 0..1 and the
     * window is never empty.
     */
    fun cropWindowFor(sourceAspect: Double, targetAspect: Double): Rect {
        if (sourceAspect <= 0.0 || targetAspect <= 0.0) return Rect(0f, 0f, 1f, 1f)
        return if (sourceAspect > targetAspect) {
            // Wider source: crop the SIDES. The kept width fraction = target/source.
            val keep = (targetAspect / sourceAspect).coerceIn(0.0, 1.0)
            val side = (1.0 - keep) / 2.0
            Rect(side.toFloat(), 0f, (1.0 - side).toFloat(), 1f)
        } else {
            // Taller source: crop TOP/BOTTOM. The kept height fraction = source/target.
            val keep = (sourceAspect / targetAspect).coerceIn(0.0, 1.0)
            val vert = (1.0 - keep) / 2.0
            Rect(0f, vert.toFloat(), 1f, (1.0 - vert).toFloat())
        }
    }

    /**
     * P2.9 — parses a canvas `backgroundHex` ("#RRGGBB" or "#RRGGBBAA") into GL clear-color
     * floats (r, g, b, a in 0..1). Malformed or NULL values return null (callers keep the
     * default opaque black); "#000000" parses to black — callers compare against it to decide
     * whether the color is the default.
     */
    fun parseBackgroundHex(hex: String?): FloatArray? {
        if (hex == null) return null
        val clean = hex.trim().removePrefix("#")
        if (clean.length != 6 && clean.length != 8) return null
        val rgb = clean.take(6)
        val alphaHex = if (clean.length == 8) clean.substring(6, 8) else "FF"
        val r = rgb.substring(0, 2).toLongOrNull(16)?.let { it / 255.0 } ?: return null
        val g = rgb.substring(2, 4).toLongOrNull(16)?.let { it / 255.0 } ?: return null
        val b = rgb.substring(4, 6).toLongOrNull(16)?.let { it / 255.0 } ?: return null
        val a = alphaHex.toLongOrNull(16)?.let { it / 255.0 } ?: return null
        return floatArrayOf(
            r.coerceIn(0.0, 1.0).toFloat(),
            g.coerceIn(0.0, 1.0).toFloat(),
            b.coerceIn(0.0, 1.0).toFloat(),
            a.coerceIn(0.0, 1.0).toFloat(),
        )
    }

    /** True when [hex] is a parsable color OTHER than opaque black (needs a real clear). */
    fun isNonDefaultBackground(hex: String?): Boolean {
        val parsed = parseBackgroundHex(hex) ?: return false
        return !(parsed[0] == 0f && parsed[1] == 0f && parsed[2] == 0f && parsed[3] == 1f)
    }
}
