package app.clipforge.media.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.media.rendering.RenderScene
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.media.api.ExportBackendKind
import app.clipforge.media.api.ExportRoute

/**
 * ExportBackendRouter: the ONE routing decision between the two export backends, made BEFORE
 * any encoding starts
 */
object ExportBackendRouter {

    /** Transition types the Transformer backend renders (alpha fade family). */
    private val TRANSFORMER_TRANSITIONS =
        setOf("transition.fade", "transition.dissolve")

    /** Effects the Transformer path renders differently from the preview: only the GL backend does them justice. */
    internal val PARITY_EFFECTS = setOf("effect.lut", "effect.blur")

    /**
     * Decides the backend for [project] on a device with [caps] (null caps = unknown device — only
     * capability WARNINGS are skipped, routing itself is model-driven and never depends on the
     * device).
     */
    fun route(
        project: EditorProject,
        caps: DeviceCapabilities?,
        settings: ExportSettings = ExportSettings(),
    ): ExportRoute {
        val plan = TimelineRenderPlan.fromProject(project)
        val forced = mutableListOf<String>()

        val visibleVideoTracks =
            project.timeline.videoTracks.filter { !it.hidden && it.clips.isNotEmpty() }
        val visibleClips = visibleVideoTracks.flatMap { it.clips }.filter { it.enabled }

        // 1. More than one visible video track → stacked composition.
        if (visibleVideoTracks.size > 1) {
            forced += "multiple visible video tracks"
        }

        // 2. TRUE cross-track overlap (half-open interval intersection) — PiP.
        val overlapped = TransformerExportService.crossTrackOverlapsStatic(plan.segments)
        if (overlapped.isNotEmpty()) {
            forced += "overlapping clips on different video tracks (picture-in-picture)"
        }

        // 2b. Still-image clips on a video track: the Transformer path only
        //     handles video sources.
        if (plan.stills.isNotEmpty()) forced += "image clips"

        // 3. Image overlay tracks (logos/watermarks) — Transformer renders no
        // image layers.
        if (project.timeline.overlayTracks.any { !it.hidden && it.clips.any { c -> c.enabled } }) {
            forced += "image overlay layers"
        }

        // 4. Spatial/complex transitions the Transformer path cannot apply
        //    (it only maps fade/dissolve to alpha).
        val transitionIds = visibleClips.flatMap { listOfNotNull(it.transitionInId, it.transitionOutId) }.toSet()
        val spatial = project.transitions.filter {
            it.id in transitionIds && it.typeId !in TRANSFORMER_TRANSITIONS
        }
        if (spatial.isNotEmpty()) {
            forced += "spatial transitions (${spatial.map { it.typeId.removePrefix("transition.") }.distinct().joinToString()})"
        }

        // 5. Composition-only per-clip features stored in extras: blend
        //    modes, masks, chroma key (the Transformer path ignores them) and background
        //    removal (its subject matte comes from the GL cutout stage only).
        if (visibleClips.any { it.extras.containsKey("chromaKey") }) forced += "chroma key"
        if (visibleClips.any {
                it.extras.containsKey(app.clipforge.core.model.rendering.BackgroundRemoval.EXTRA_KEY)
            }
        ) forced += "background removal"
        if (visibleClips.any { it.extras.containsKey("blendMode") }) forced += "blend modes"
        if (visibleClips.any { it.extras.containsKey("mask") }) forced += "masks"

        // 5b. Animated effect intensities: the Transformer path applies effects with STATIC parameters
        // — animated ones would freeze.
        if (project.effects.any { fx ->
                visibleClips.any { c -> fx.id in c.effectIds } && fx.keyframes.isNotEmpty() &&
                    !app.clipforge.core.model.audio.AudioEffectSchema.isKnown(fx.typeId)
            }
        ) forced += "animated effect parameters"

        // 5d. Animated opacity: the Transformer path renders opacity via a per-item AlphaScale
        // constant — an OPACITY keyframe curve would freeze at one value. Static opacity is fine
        // (AlphaScale).
        if (visibleClips.any { c ->
                c.keyframes.orEmpty().any { it.property == Keyframe.KeyframeProperty.OPACITY }
            }
        ) forced += "animated opacity"

        // 5e. Fill/crop fit modes: the Transformer path always letterboxes with Presentation
        // LAYOUT_SCALE_TO_FIT; FILL/CROP per-clip scaling exists only in the GL composition
        // (RenderScene.fitRect).
        if (visibleClips.any { c -> c.transform.fitMode != Transform.FitMode.FIT }) {
            forced += "fill/crop fit modes"
        }

        // Frame crop is applied only by the GL composition.
        if (visibleClips.any { c -> c.transform.isCropped || c.transform.flipHorizontal }) {
            forced += "frame crop or flip"
        }

        // 5e-iii. Rounded corners: the corner SDF exists only in the GL composition shader;
        // the Transformer path ignores clip.transform.cornerRadius completely, so a
        // single-track rounded-corner clip would export with square corners.
        if (visibleClips.any { c -> c.transform.cornerRadius > 0f }) {
            forced += "rounded corners"
        }

        // 5e-ii. P2.9: a NON-BLACK canvas background only renders on the GL composition backend
        // (the Transformer path always clears to black); the GL clear honors canvas.backgroundHex.
        if (app.clipforge.media.rendering.RenderScene.isNonDefaultBackground(project.canvas.backgroundHex)) {
            forced += "canvas background color"
        }

        // 5f. HEVC: only the GL composition backend configures the encoder mime directly; the
        // Transformer path is AVC-only. Routing keeps the codec choice instead of silently re-encoding
        // as H.264.
        if (settings.codec == ExportSettings.VideoCodec.H265) {
            forced += "H.265 codec (GL composition backend)"
        }

        // 5c. Effect-capability routing: every ACTIVE effect on a visible clip must be renderable by
        // the chosen backend.
        val activeEffectIds = visibleClips.flatMap { it.effectIds }.toSet()
        // Audio effects ride the video clip's own audio through the mixdown on BOTH backends;
        // they are not video effects and must not force the GL path.
        val unsupported = project.effects.filter { fx ->
            fx.id in activeEffectIds && fx.enabled &&
                !app.clipforge.core.model.audio.AudioEffectSchema.isKnown(fx.typeId) &&
                !app.clipforge.core.model.feature.EffectCapabilities.transformerCanRender(fx.typeId)
        }
        if (unsupported.isNotEmpty()) {
            val names = unsupported.map { it.typeId.removePrefix("effect.") }.distinct().joinToString()
            forced += "effects the Media3 path cannot render ($names)"
        }

        // 5c-iii. Preview / export parity: the Transformer's single shader program never binds
        // the 3D LUT texture (a LUT-graded clip would export un-graded), and its blur is a
        // five-tap kernel where the preview and the GL export run the multi-pass Gaussian.
        // An active LUT or blur on a visible clip therefore takes the GL composition backend.
        val parityEffects = project.effects.filter { fx ->
            fx.id in activeEffectIds && fx.enabled && fx.typeId in PARITY_EFFECTS
        }
        if (parityEffects.isNotEmpty()) {
            val names = parityEffects.map { it.typeId.removePrefix("effect.") }.distinct().joinToString()
            forced += "LUT / multi-pass blur the Media3 path renders differently ($names)"
        }

        // 5c-ii. Effect-ORDER capability: the Transformer path folds every chain into a FIXED
        // sequence (stock Media3 effects first, then one CustomShaderEffect for the GL-only
        // family) and collapses repeated contrast/saturation into one. A chain it cannot
        // express IN ORDER (a GL-only effect before/between stock ones, or repeated
        // contrast/saturation) would render differently from the preview — the GL composition
        // backend renders the chain exactly as the preview does.
        val orderIncapable = visibleClips.mapNotNull { clip ->
            val chain = project.effectsInClipOrder(clip).filter { fx -> fx.enabled }
            if (app.clipforge.media.effects.EffectTranslation.canTranslateInOrder(chain)) null
            else clip.id
        }
        if (orderIncapable.isNotEmpty()) {
            val duplicated = visibleClips.any { clip ->
                val chain = project.effectsInClipOrder(clip).filter { fx -> fx.enabled }
                chain.count { it.typeId == "effect.contrast" } > 1 ||
                    chain.count { it.typeId == "effect.saturation" } > 1
            }
            forced += if (duplicated) {
                "repeated contrast/saturation effects the Media3 path cannot fold (clip ${orderIncapable.first()})"
            } else {
                "effect order the Media3 path cannot express (clip ${orderIncapable.first()})"
            }
        }

        // 6. More text/subtitle overlays than the Transformer burn-in cap —
        //    the GL path has no cap (no silent truncation via routing).
        val textCount = (project.timeline.textTracks + project.timeline.subtitleTracks)
            .filter { !it.hidden }
            .sumOf { track -> track.clips.count { it.enabled } }
        if (textCount > TransformerExportService.MAX_TEXT_OVERLAYS) {
            forced += "more than ${TransformerExportService.MAX_TEXT_OVERLAYS} text/subtitle overlays"
        }

        // 6b.
        if (hasStyledText(project)) {
            forced += "styled/positioned text (the GL backend renders it exactly like the preview)"
        }

        val warnings = buildList {
            // Layer-pressure advisory: the GL renderer does not truncate, but very deep stacks warn the
            // user about performance.
            val peak = peakLayerCount(project)
            val limit = app.clipforge.media.rendering.CompositionEngine.activeLayerLimit(lowRamDevice = false)
            if (peak > limit) {
                add("$peak simultaneous layers (recommended limit $limit) — rendering may be slow.")
            }
            // H.264-specific: never warn "No hardware H.264 encoder" when the user picked
            // H.265 — the H.264 capability is irrelevant to that export.
            if (caps != null && settings.codec == ExportSettings.VideoCodec.H264 &&
                !caps.canHardwareEncode("video/avc")
            ) {
                add("No hardware H.264 encoder — export will use software encoding (slower).")
            }
            if (caps != null && settings.codec == ExportSettings.VideoCodec.H265 &&
                !caps.canHardwareEncode("video/hevc")
            ) {
                add("No hardware H.265 encoder — export will use software HEVC encoding (slower).")
            }
            val (w, h) = settings.outputSize(project.canvas.width, project.canvas.height)
            val codecLimits = caps?.encoderLimitsFor(settings.codec.mimeType)
            if (caps != null && codecLimits != null && !codecLimits.supportsSize(w, h)) {
                add(
                    "Requested $w×$h exceeds the hardware encoder limit (${codecLimits.describe}) — export may fail.",
                )
            }
        }

        return if (forced.isEmpty()) {
            ExportRoute(
                backend = ExportBackendKind.TRANSFORMER,
                reason = "Single-layer timeline — Media3 Transformer path (fully compatible).",
                warnings = warnings,
            )
        } else {
            ExportRoute(
                backend = ExportBackendKind.GL_COMPOSITION,
                reason = "GL composition export — required for: ${forced.joinToString("; ")}.",
                forcedBy = forced,
                warnings = warnings,
            )
        }
    }

    /**
     * Peak simultaneous layer count over the timeline, sampled every 500ms. Pure — used for the
     * layer-pressure advisory, never for truncation.
     */
    fun peakLayerCount(project: EditorProject, stepUs: Long = 500_000L): Int {
        val plan = TimelineRenderPlan.fromProject(project)
        val duration = plan.durationUs
        if (duration <= 0L) return 0
        var peak = 0
        var t = 0L
        while (t <= duration) {
            peak = maxOf(peak, RenderScene.buildAt(project, t).size)
            t += stepUs
        }
        return peak
    }

    /**
     * TRUE if any ENABLED text/subtitle clip (on a visible track, with non-blank text) renders
     * differently in the preview than the Transformer burn-in (TimedTextOverlay) can
     */
    fun hasStyledText(project: EditorProject): Boolean {
        val textClips = (project.timeline.textTracks + project.timeline.subtitleTracks)
            .filter { !it.hidden }
            .flatMap { it.clips }
            .filterIsInstance<app.clipforge.core.model.project.TextClip>()
            .filter { it.enabled && it.text.isNotBlank() }
        return textClips.any { tc ->
            val s = tc.style
            // Faded text (fadeInUs/fadeOutUs > 0) also needs the GL path — TimedTextOverlay renders
            // constant-opacity captions; the GL scene modulates opacity over time like the preview does.
            tc.fadeInUs > 0L || tc.fadeOutUs > 0L ||
                // Entrance / exit / loop text animation: sampled per frame by the GL scene only.
                app.clipforge.core.model.animation.TextAnimation.isActive(
                    app.clipforge.core.model.animation.TextAnimation.decode(tc),
                ) ||
                s.rtl ||
                // Background box: GL draws it full width; a Transformer span only hugs glyphs.
                s.backgroundColorHex != null ||
                (s.strokeColorHex != null && s.strokeWidthPx > 0f) ||
                s.shadowRadiusPx > 0f ||
                s.alignment != app.clipforge.core.model.project.TextStyle.TextAlignment.CENTER ||
                tc.transform != Transform()
        }
    }
}
