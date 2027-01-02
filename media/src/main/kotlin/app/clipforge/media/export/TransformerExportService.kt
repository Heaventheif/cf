@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.clipforge.media.export


import app.clipforge.core.model.export.ExportRefusals
import android.content.Context
import android.os.Handler
import android.net.Uri
import android.os.Looper
import com.google.common.collect.ImmutableList
import androidx.media3.common.MediaItem
import androidx.media3.effect.AlphaScale
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.Track
import app.clipforge.core.model.timeline.TimelineRenderPlan
import java.io.File
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import app.clipforge.core.model.export.EncoderConfigPolicy
import app.clipforge.core.model.export.ExportSettings

/**
 * Spike A — Media3 Transformer export path: trim, merge (sequence), speed. Cancellable at the
 * coroutine level (Transformer.cancel on cancellation).
 */
class TransformerExportService(private val context: Context) {

    companion object {

        /**
         * The effect chain of one clip in the CLIP's effectIds order (WP2 single source of
         * truth), enabled effects only. Pure; shared by the instance path and tests.
         */
        fun clipEffectsStatic(project: EditorProject, clipId: String): List<EffectInstance> {
            val clip = project.timeline.videoTracks
                .flatMap { it.clips }
                .firstOrNull { it.id == clipId } ?: return emptyList()
            return project.effectsInClipOrder(clip).filter { it.enabled }
        }
        /** Width (dp) of the editor preview the text sizes are authored against. */
        const val MAX_TEXT_OVERLAYS = 300

        /**
         * The EXACT frame rate the FrameDropEffect aligns to — the effective rate as a float
         * (30000/1001 → 29.97f), NEVER the nominal integer (29.97 → 30): a 30 fps grid over
         * NTSC content misaligns every slot after the first seconds (~2 frames/minute skew).
         */
        fun frameDropFps(settings: ExportSettings): Float =
            settings.effectiveFps.fpsDouble.toFloat()

        /**
         * Pure cross-track overlap detection: two segments from DIFFERENT tracks overlap when their
         * half-open intervals [start, end) intersect — max(start) < min(end).
         */
        fun crossTrackOverlapsStatic(
            segments: List<TimelineRenderPlan.Segment>,
        ): List<TimelineRenderPlan.Segment> {
            val byTrack = segments.groupBy { it.trackIndex }
            val trackIndices = byTrack.keys.sorted()
            val overlapped = linkedMapOf<String, TimelineRenderPlan.Segment>()   // stable, deduped
            for (i in trackIndices.indices) for (j in i + 1 until trackIndices.size) {
                val a = byTrack.getValue(trackIndices[i])
                val b = byTrack.getValue(trackIndices[j])
                for (sa in a) for (sb in b) {
                    if (maxOf(sa.startUs, sb.startUs) < minOf(sa.endUs, sb.endUs)) {
                        overlapped[sa.clipId] = sa
                        overlapped[sb.clipId] = sb
                    }
                }
            }
            return overlapped.values.toList()
        }

        /**
         * Pure: the video sequence exactly as `exportProject` plays it — leading, inner and
         * trailing gaps keep their real duration (the timeline is exported as the preview shows
         * it), so a clip's position in the sequence equals its timeline position.
         */
        fun sequenceSteps(
            segments: List<TimelineRenderPlan.Segment>,
            totalUs: Long,
        ): List<SequenceStep> {
            val steps = mutableListOf<SequenceStep>()
            var cursor = 0L
            for (clip in segments.sortedWith(compareBy({ it.startUs }, { it.trackIndex }, { it.clipId }))) {
                val gap = clip.startUs - cursor
                if (gap > 0) steps += SequenceStep.Gap(gap)
                steps += SequenceStep.Item(clip)
                cursor = clip.endUs
            }
            // Trailing gap (timeline ends with empty space): keep it so the
            // total equals durationUs (text/subtitles may live there).
            val trailing = totalUs - cursor
            if (trailing > 0) steps += SequenceStep.Gap(trailing)
            return steps
        }

        /**
         * Pure: the presentation time Media3 hands a PER-ITEM effect (KeyframedTransformEffect,
         * TransitionAlphaEffect, …) for a frame [clipLocalUs] into [segment].
         *
         * Timebase (Media3 1.11.1, read from `SequenceRenderersFactory$SequenceVideoRenderer`):
         * the Transformer overrides the renderer's buffer timestamp adjustment with
         * `startPositionUs − period.positionInWindowUs` (`TransformerUtil
         * .getOffsetToCompositionTimeUs`), so a decoded frame reaches the effect chain at
         * *clip-local time + the item's offset in the sequence* — the composition timeline,
         * with every `addGap` counted. ClippingConfiguration makes the clip-local part start at
         * 0 at the clip's in-point; it does NOT reset the item offset. Item effects therefore
         * evaluate on the same timeline as the composition-level `TimedTextOverlay`, which is why
         * [app.clipforge.media.effects.KeyframedTransformEffect] subtracts the clip's timeline
         * start and the transition effects use absolute clip windows.
         */
        fun itemEffectPresentationTimeUs(segment: TimelineRenderPlan.Segment, clipLocalUs: Long): Long =
            segment.startUs + clipLocalUs
    }

    /** One entry of the video sequence the Transformer plays: a gap or a clip. */
    sealed class SequenceStep {
        data class Gap(val durationUs: Long) : SequenceStep()
        data class Item(val segment: TimelineRenderPlan.Segment) : SequenceStep()
    }

    sealed class ExportOutcome {
        data class Success(val outputFile: File, val result: ExportResult) : ExportOutcome()
        data class Failure(val reason: String, val cause: Exception?) : ExportOutcome()
    }

    /**
     * Full-project export: every video clip (trim, speed, order), ALL audio (video audio, detached
     * audio, music — mixed by [AudioMixdown] into one track so volume, fades, mute and speed are
     * honoured), burned-in text and subtitles, and the user's resolution / fps / quality choices.
     */
    suspend fun exportProject(
        project: EditorProject,
        settings: ExportSettings,
        output: File,
        onProgress: (Float) -> Unit = {},
    ): ExportOutcome {
        // shared render plan (same model the preview consumes)
        val renderPlan = TimelineRenderPlan.fromProject(project)
        // Plan §2.2: refuse with the offending file named, never drop silently. This path renders
        // video only, so a stills-only timeline counts as empty.
        ExportRefusals.refusalFor(renderPlan, stillsCount = false)?.let {
            return ExportOutcome.Failure(it, null)
        }
        // Overlap across tracks: the plan exposes all candidates; export can only render ONE layer per
        // instant.
        val overlapped = crossTrackOverlaps(renderPlan.segments)
        if (overlapped.isNotEmpty()) {
            return ExportOutcome.Failure(
                "Export cannot render stacked video layers yet (multi-track compositing " +
                    "is not implemented). Overlapping clip(s): " +
                    overlapped.joinToString { "'${it.clipId}'" } + ". " +
                    "Remove or separate the overlapping clips to export.",
                null,
            )
        }
        val clips = renderPlan.segments
            .sortedWith(compareBy({ it.startUs }, { it.trackIndex }, { it.clipId }))
        if (clips.isEmpty()) return ExportOutcome.Failure("Nothing on the timeline to export.", null)

        val (rawWidth, rawHeight) = settings.outputSize(project.canvas.width, project.canvas.height)

        // Phase 3.1 parity fix: the SAME codec-alignment + size gate the GL composition path
        // applies — hardware encoders reject misaligned dimensions, and the aligned size can
        // exceed what pre-flight validated (1080 → 1088 under a 16-alignment), so the gate
        // re-runs with the aligned values and the encoder's own limits.
        val videoMime = settings.codec.mimeType
        val codecCapabilities = CodecCapabilityInspector()
        val constraints = codecCapabilities.encoderConstraintsFor(videoMime)
        val (width, height) = EncoderConfigPolicy.alignToCodec(
            rawWidth, rawHeight, constraints.widthAlignment, constraints.heightAlignment,
        )
        settings.sizeProblemForOutputSize(
            width, height, encoderLimits = constraints.limits,
        )?.let {
            return ExportOutcome.Failure(it, null)
        }

        // GAP SEMANTICS (documented decision): the timeline is exported AS THE PREVIEW SHOWS IT — a
        // gap keeps its real duration in the output (EditedMediaItemSequence.Builder.addGap), so
        // positions and total duration match TimelineRenderPlan exactly.
        fun outTime(timelineUs: Long): Long = timelineUs.coerceIn(0L, renderPlan.durationUs)
        val total = renderPlan.durationUs

        // audio: one mixdown for the whole timeline the ONE shared contribution builder (same list the
        // GL composition path mixes — audio parity between backends by construction; required-audio
        // failures are named and loud).
        val contributions = AudioMixdown.contributionsFor(project, renderPlan)
        val mixFile = File(context.cacheDir, "export_mix_${System.currentTimeMillis()}.wav")
        try {
            val hasAudio = try {
                AudioMixdown.render(context, contributions, total, mixFile)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Cancellation must propagate: converting it to a Failure
                // reported a cancelled export as "failed" instead.
                throw e
            } catch (e: Exception) {
                // Audio problems are LOUD, not silent — the user asked for a video WITH sound; a mixdown
                // failure surfaces as a real export failure with a reason, never a silent video.
                mixFile.delete()
                return ExportOutcome.Failure("Audio export failed: ${e.message ?: e.javaClass.simpleName}", e)
            }

            // Video sequence: clips AT THEIR TIMELINE POSITIONS with real gaps between them (addGap keeps
            // the output duration equal to TimelineRenderPlan.durationUs, matching the preview)
            val sequenceBuilder = EditedMediaItemSequence.Builder()
            for (step in sequenceSteps(clips, total)) {
                when (step) {
                    is SequenceStep.Gap -> sequenceBuilder.addGap(step.durationUs)
                    is SequenceStep.Item -> sequenceBuilder.addItem(
                        buildVideoItem(project, step.segment, settings, width, height),
                    )
                }
            }
            val videoSequence = sequenceBuilder.build()

            val sequences = mutableListOf(videoSequence)
            if (hasAudio) {
                val audioItem = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(mixFile)))
                    .setRemoveVideo(true)
                    .build()
                sequences += EditedMediaItemSequence.Builder(audioItem).build()
            }

            // Text + subtitles burned into the picture Timeline time == output time: overlay starts use
            // the ORIGINAL timeline positions (no compaction), so text lines up with what the preview
            // showed.
            val overlays = buildList<TimedTextOverlay> {
                fun addAll(tracks: List<Track>, subtitle: Boolean) {
                    tracks.filter { !it.hidden }.forEach { track ->
                        track.clips.filterIsInstance<TextClip>().filter { it.enabled }.forEach { tc ->
                            if (tc.text.isBlank()) return@forEach
                            val start = outTime(tc.timelineStartUs)
                            if (start >= total) return@forEach
                            // ONE formula now: the EXACT TextRenderer scaling constants.
                            val sizePx = (tc.style.fontSizeSp *
                                app.clipforge.media.rendering.TextRenderer.BASE_PX_PER_SP *
                                (width / app.clipforge.media.rendering.TextRenderer.REF_WIDTH_PX))
                                .toInt().coerceAtLeast(10)
                            add(
                                TimedTextOverlay(
                                    tc.text, start, start + tc.durationOnTimelineUs, tc.style, sizePx, subtitle,
                                    maxWidthPx = width,
                                ),
                            )
                        }
                    }
                }
                addAll(project.timeline.textTracks, false)
                addAll(project.timeline.subtitleTracks, true)
            }.take(MAX_TEXT_OVERLAYS)

            val compositionBuilder = Composition.Builder(sequences)
            if (overlays.isNotEmpty()) {
                @Suppress("UNCHECKED_CAST")
                val overlayList: List<TextureOverlay> =
                    ImmutableList.copyOf(overlays) as List<TextureOverlay>
                compositionBuilder.setEffects(
                    Effects(emptyList(), listOf(OverlayEffect(overlayList)))
                )
            }
            return runTransformer(
                compositionBuilder.build(), output,
                codec = settings.codec,
                videoBitrate = settings.videoBitrate(width, height),
                onProgress = onProgress,
            )
        } finally {
            mixFile.delete()
        }
    }

    /** Effect chain of one clip (by id) from the project's effect instances. */
    /**
     * TRUE cross-track overlap detection: two segments from DIFFERENT tracks overlap when their
     * half-open intervals [start, end) intersect.
     */
    private fun crossTrackOverlaps(segments: List<TimelineRenderPlan.Segment>): List<TimelineRenderPlan.Segment> =
        crossTrackOverlapsStatic(segments)

    /** One video EditedMediaItem: trim window, speed, fps, presentation, chain effects. */
    private fun buildVideoItem(
        project: EditorProject,
        clip: TimelineRenderPlan.Segment,
        settings: ExportSettings,
        width: Int,
        height: Int,
    ): EditedMediaItem {
        val mediaItem = MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    // Phase 3.1: ROUND TO NEAREST ms (ClippingConfiguration is millisecond-
                    // granular) instead of TRUNCATING — the old floor lost up to 999 µs of the
                    // trim on every clip; rounding halves the worst-case error to ≤ 500 µs.
                    .setStartPositionMs((clip.sourceInUs + 500) / 1000)
                    .setEndPositionMs((clip.sourceOutUs + 500) / 1000)
                    .build()
            )
            .build()
        val videoEffects = buildList {
            add(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
            if (clip.speed != 1.0) add(SpeedChangeEffect(clip.speed.toFloat()))
            // The EXACT effective rate (NTSC-aware): the nominal integer skewed the drop
            // grid for 29.97/23.976 content (~2 frames/minute).
            add(FrameDropEffect.createDefaultFrameDropEffect(frameDropFps(settings)))
            // P4-3 / color effects (brightness/contrast/saturation/ temperature/tint) via stock Media3 GPU
            // effects.
            // Low #19: resolve the clip's effects ONCE (was called twice per clip).
            val effects = clipEffects(project, clip.clipId)
            addAll(
                app.clipforge.media.effects.EffectTranslation.toMedia3Effects(effects),
            )
            // GL-only effects (blur/sharpen/vignette/colorgrade) through a custom shader that REUSES
            // EffectShaders' GLSL — the same generator the GL composition preview uses (unified
            // behaviour).
            app.clipforge.media.effects.CustomShaderEffect.forChain(effects)?.let { add(it) }
            clipTransformEffect(project, clip, width, height)?.let { add(it) }
            // Static opacity through AlphaScale (the same sampleTransform the GL path uses).
            clipAlphaEffect(project, clip)?.let { add(it) }
            // fade/dissolve transitions at the clip's boundaries — the same Transitions visibility curve
            // the GL composition uses.
            transitionEffects(project, clip).forEach { add(it) }
        }
        return EditedMediaItem.Builder(mediaItem)
            .setRemoveAudio(true)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
    }

    /** fade/dissolve transition effects for one segment. */
    private fun transitionEffects(
        project: EditorProject,
        clip: TimelineRenderPlan.Segment,
    ): List<androidx.media3.effect.GlEffect> {
        val modelClip = project.timeline.videoTracks
            .flatMap { it.clips }
            .firstOrNull { it.id == clip.clipId } ?: return emptyList()
        val out = mutableListOf<androidx.media3.effect.GlEffect>()
        project.transitions.firstOrNull { it.id == modelClip.transitionInId }?.let { t ->
            if (t.typeId == "transition.fade" || t.typeId == "transition.dissolve") {
                // Preview parity: the fade spans the clip's start window (progressWithinClip), not a
                // boundary-centered ramp — the GL composition path (RenderScene.transitionState) uses the same
                // window, so preview and export agree.
                out += app.clipforge.media.effects.TransitionAlphaEffect.incomingWithinClip(t, clip.startUs, clip.endUs)
            }
        }
        project.transitions.firstOrNull { it.id == modelClip.transitionOutId }?.let { t ->
            if (t.typeId == "transition.fade" || t.typeId == "transition.dissolve") {
                out += app.clipforge.media.effects.TransitionAlphaEffect.outgoingWithinClip(t, clip.startUs, clip.endUs)
            }
        }
        return out
    }

    private fun clipEffects(project: EditorProject, clipId: String): List<EffectInstance> =
        clipEffectsStatic(project, clipId)

    /** The transform of one clip as a Media3 [MatrixTransformation] — keyframed or static. */
    private fun clipTransformEffect(
        project: EditorProject,
        clip: TimelineRenderPlan.Segment,
        width: Int,
        height: Int,
    ): androidx.media3.effect.MatrixTransformation? {
        val modelClip = project.timeline.videoTracks
            .flatMap { it.clips }
            .firstOrNull { it.id == clip.clipId } ?: return null
        val base = modelClip.transform
        val keyframes = modelClip.keyframes.orEmpty()
        val identity = base.positionX == 0.5f && base.positionY == 0.5f &&
            base.scale == 1.0f && base.rotationDegrees == 0f
        if (identity && keyframes.isEmpty()) return null
        return app.clipforge.media.effects.KeyframedTransformEffect(
            base = base,
            keyframes = keyframes,
            clipTimelineStartUs = clip.startUs,
            // Canvas aspect (width/height): the rotation must run in pixel-proportional
            // space like the GL vertex shader — see KeyframedTransformEffect.
            canvasAspect = width.toFloat() / height.toFloat(),
        )
    }

    /**
     * Static clip opacity for the Transformer path via [AlphaScale] (opacity is not expressible as
     * a matrix).
     */
    private fun clipAlphaEffect(
        project: EditorProject,
        clip: TimelineRenderPlan.Segment,
    ): androidx.media3.effect.GlEffect? {
        val modelClip = project.timeline.videoTracks
            .flatMap { it.clips }
            .firstOrNull { it.id == clip.clipId } ?: return null
        val hasOpacityKeyframes = modelClip.keyframes.orEmpty()
            .any { it.property == app.clipforge.core.model.project.Keyframe.KeyframeProperty.OPACITY }
        if (hasOpacityKeyframes) return null
        val alpha = modelClip.transform.opacity
        if (alpha >= 1f) return null
        return AlphaScale(alpha.coerceIn(0f, 1f))
    }

    private suspend fun runTransformer(
        composition: Composition,
        output: File,
        codec: ExportSettings.VideoCodec = ExportSettings.VideoCodec.H264,
        videoBitrate: Int? = null,
        onProgress: (Float) -> Unit = {},
    ): ExportOutcome =
        suspendCancellableCoroutine { cont ->
            // Media3 Transformer must be created, started and cancelled on a thread with a Looper (the
            // application main thread by default).
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                if (!cont.isActive) return@post
                // Codec honouring: the user's H.264/H.265 choice maps to the Media3 mime
                // directly — the router already forces the GL backend for H265 (the Transformer path
                // is AVC-only in practice), so this line is the honest mapping for whichever codec
                // reaches here; an explicit switch beats a hardcoded VIDEO_H264 that silently
                // contradicted settings.codec whenever a caller bypassed the router.
                val transformerBuilder = Transformer.Builder(context)
                    .setVideoMimeType(codec.media3Mime)
                if (videoBitrate != null) {
                    transformerBuilder.setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(
                                VideoEncoderSettings.Builder().setBitrate(videoBitrate).build()
                            )
                            .build()
                    )
                }
                val transformer = transformerBuilder.build()
                // Low #19: stop the progress poller explicitly on completion/error/cancel (it used
                // to keep the transformer reachable for up to 400 ms after finishing).
                var poll: Runnable? = null

                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) {
                        poll?.let(mainHandler::removeCallbacks)
                        poll = null
                        if (cont.isActive) cont.resume(ExportOutcome.Success(output, result))
                    }

                    override fun onError(
                        composition: Composition,
                        result: ExportResult,
                        exception: ExportException,
                    ) {
                        poll?.let(mainHandler::removeCallbacks)
                        poll = null
                        if (cont.isActive) {
                            cont.resume(
                                ExportOutcome.Failure(exception.message ?: "Transformer export failed", exception)
                            )
                        }
                    }
                })

                transformer.start(composition, output.absolutePath)

                // Real progress: poll the transformer on the main thread.
                val holder = ProgressHolder()
                val poller = object : Runnable {
                    override fun run() {
                        if (!cont.isActive) return
                        val state = transformer.getProgress(holder)
                        if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                            onProgress((holder.progress / 100f).coerceIn(0f, 1f))
                        }
                        mainHandler.postDelayed(this, 400L)
                    }
                }
                poll = poller
                mainHandler.postDelayed(poller, 400L)

                cont.invokeOnCancellation {
                    // Cancellation can arrive from any thread; Transformer.cancel()
                    // must run on the main thread too.
                    mainHandler.post {
                        poll?.let(mainHandler::removeCallbacks)
                        poll = null
                        runCatching { transformer.cancel() }
                    }
                }
            }
        }
}
