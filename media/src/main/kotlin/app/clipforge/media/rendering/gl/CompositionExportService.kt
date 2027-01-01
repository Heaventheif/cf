package app.clipforge.media.rendering.gl

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGLExt
import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.export.AudioMixdown
import app.clipforge.media.export.CodecCapabilityInspector
import app.clipforge.core.model.export.EncoderConfigPolicy
import app.clipforge.media.export.ExportFrameGrid
import app.clipforge.media.export.GlExportFlags
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.timeline.Fps
import app.clipforge.media.export.ExportTelemetry
import app.clipforge.media.export.InterleavedMuxWriter
import app.clipforge.media.export.MuxTrack
import app.clipforge.media.export.MuxerSession
import app.clipforge.media.export.TAG
import app.clipforge.media.export.TempFileScope
import app.clipforge.core.model.timeline.TimelineRenderPlan
import java.io.File
import kotlinx.coroutines.CancellationException

/**
 * CompositionExportService: the GL export path. Threading: one dedicated render thread
 * (HandlerThread) owns EGL + GL + codec (MediaCodec + SurfaceTexture must share one thread).
 */
class CompositionExportService(
    private val context: Context,
    private val codecCapabilities: CodecCapabilityInspector = CodecCapabilityInspector(),
) {

    sealed class ExportOutcome {
        data class Success(val outputFile: File) : ExportOutcome()
        /** Video exported, but the audio track could not be muxed in (named). */
        data class SuccessWithAudioWarning(val outputFile: File, val reason: String = "") : ExportOutcome()
        data class Failure(val reason: String, val cause: Exception?) : ExportOutcome()
    }

    fun exportProject(
        project: EditorProject,
        settings: ExportSettings,
        output: File,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): ExportOutcome {
        // Configuration first, execution second: every "cannot export" answer (empty timeline,
        // missing media, zero duration, an output size the encoder refuses) is decided before the
        // audio mixdown renders a single sample. encodeVideo re-runs the size gate as defense in
        // depth for direct callers.
        val prepared =
            when (val preparation = ExportPreparation.prepare(project, settings, codecCapabilities)) {
                is ExportPreparation.Refused -> return ExportOutcome.Failure(preparation.reason, null)
                is ExportPreparation.Ready -> preparation.export
            }
        val plan = prepared.plan
        val width = prepared.width
        val height = prepared.height
        val durationUs = prepared.durationUs

        // audio: same mixdown as the Transformer path (the ONE shared contribution builder +
        // required-audio semantics)
        val contributions = AudioMixdown.contributionsFor(project, plan)
        val mixFile = File(context.cacheDir, "export_mix_${System.currentTimeMillis()}.wav")
        // Every temp file of this export: deleted on failure and cancel; on success only the
        // mix WAV goes and the output stays.
        val temps = TempFileScope(mutableListOf(mixFile, output))
        val hasAudio = try {
            if (contributions.isEmpty()) false
            else runCancellableBlocking(isCancelled) {
                AudioMixdown.render(context, contributions, durationUs, mixFile)
            }
        } catch (e: CancellationException) {
            temps.cleanup()
            return ExportOutcome.Failure("Export cancelled.", null)
        } catch (e: Exception) {
            temps.cleanup()
            return ExportOutcome.Failure("Audio export failed: ${e.message}", e)
        }

        if (GlExportFlags.singlePassEnabled) {
            when (val single = exportSinglePass(
                project, plan, settings, width, height, durationUs, output, mixFile, hasAudio, onProgress, isCancelled,
            )) {
                is SinglePassOutcome.Done -> {
                    mixFile.delete()
                    return single.outcome
                }
                is SinglePassOutcome.Cancelled -> {
                    temps.cleanup()
                    return ExportOutcome.Failure("Export cancelled.", null)
                }
                is SinglePassOutcome.Failed -> {
                    if (!GlExportFlags.fallbackAfterSinglePassFailure(cancelled = false)) {
                        temps.cleanup()
                        return ExportOutcome.Failure(single.reason, single.cause)
                    }
                    android.util.Log.w(
                        TAG,
                        "single-pass export failed (${single.reason}); exporting again with the two-pass path",
                        single.cause,
                    )
                    output.delete()
                }
            }
        }

        // video: composite per frame → encoder input surface
        val video = try {
            encodeVideo(
                project, plan, settings, width, height, durationUs, onProgress, isCancelled,
                SoloVideoSink(MuxerSession(output)),
            )
        } catch (e: Exception) {
            temps.cleanup()
            return ExportOutcome.Failure("Video encoding failed: ${e.message}", e)
        }
        when (video) {
            is EncodeOutcome.Cancelled -> {
                temps.cleanup()
                return ExportOutcome.Failure("Export cancelled.", null)
            }
            is EncodeOutcome.Failed -> {
                temps.cleanup()
                return ExportOutcome.Failure(video.reason, video.cause)
            }
            is EncodeOutcome.Done -> Unit
        }

        // It is now resilient: try up to twice (fresh encoder each time); if the audio track still
        // cannot be muxed, ship the VIDEO-ONLY file and say so.
        var audioMuxedOk = true
        var audioMuxError: String? = null
        if (hasAudio) {
            audioMuxedOk = false
            for (attempt in 1..2) {
                try {
                    if (muxAudioVideo(output, mixFile, durationUs)) {
                        audioMuxedOk = true
                        break
                    }
                    audioMuxError = "the audio mux produced no output"
                    android.util.Log.e(
                        TAG,
                        "audio mux attempt $attempt produced no output (video kept)",
                    )
                } catch (e: Exception) {
                    // Keep the REAL reason: it is shown to the user next to the
                    // completed file instead of an anonymous "encoder refused".
                    audioMuxError = e.message ?: e.javaClass.simpleName
                    android.util.Log.e(
                        TAG,
                        "audio mux attempt $attempt failed: ${e.message} (video kept)", e,
                    )
                }
            }
        }
        mixFile.delete()
        return if (audioMuxedOk) {
            ExportOutcome.Success(output)
        } else {
            // The finished VIDEO survived; the audio track could not be attached. Explicit in the result
            // (not a silent video-only file): the repository surfaces this as a completion WITH a warning.
            ExportOutcome.SuccessWithAudioWarning(output, audioMuxError ?: "unknown")
        }
    }

    /** Result of the single-pass path (see documents/DESIGN_single_pass_export.md). */
    private sealed class SinglePassOutcome {
        data class Done(val outcome: ExportOutcome) : SinglePassOutcome()
        object Cancelled : SinglePassOutcome()
        data class Failed(val reason: String, val cause: Exception?) : SinglePassOutcome()
    }

    /**
     * Single-pass export: the video encoder and the AAC encoder write into ONE muxer through
     * [InterleavedMuxWriter] (video first, samples interleaved by presentation time). The mix
     * WAV is read as the video renders, so there is no video-only file and no `_final.mp4`.
     * An audio failure keeps the video and returns a warning, like the two-pass path.
     */
    private fun exportSinglePass(
        project: EditorProject,
        plan: TimelineRenderPlan,
        settings: ExportSettings,
        width: Int,
        height: Int,
        durationUs: Long,
        output: File,
        mixFile: File,
        hasAudio: Boolean,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): SinglePassOutcome {
        val session = MuxerSession(output)
        // DEFECT B: with no audio the writer must not wait for an AUDIO format that will
        // never arrive (nothing calls drop(AUDIO) on this path) — the muxer never started
        // and finish() failed. Expected = exactly the tracks that exist.
        val writer = InterleavedMuxWriter<MediaFormat>(
            session,
            expected = if (hasAudio) listOf(MuxTrack.VIDEO, MuxTrack.AUDIO) else listOf(MuxTrack.VIDEO),
        )
        var committed = false
        var audioProblem: String? = null
        try {
            val audio = if (hasAudio) SinglePassAudio(writer, mixFile, durationUs) else null
            try {
                val outcome = encodeVideo(
                    project, plan, settings, width, height, durationUs, onProgress, isCancelled,
                    SinglePassVideoSink(writer, audio),
                )
                when (outcome) {
                    is EncodeOutcome.Cancelled -> return SinglePassOutcome.Cancelled
                    is EncodeOutcome.Failed -> return SinglePassOutcome.Failed(outcome.reason, outcome.cause)
                    is EncodeOutcome.Done -> Unit
                }
                audioProblem = audio?.finish(isCancelled)
                if (audio?.cancelled == true) return SinglePassOutcome.Cancelled
                // Low #18: encodeVideo already ended the video track via sink.onVideoEnded().
                if (!writer.finish()) {
                    return SinglePassOutcome.Failed(
                        "${writer.pendingCount} encoded samples could not be written to the output file.", null,
                    )
                }
                if (!session.finish()) {
                    return SinglePassOutcome.Failed("The output file could not be finalized.", null)
                }
            } finally {
                audio?.close()
            }
            committed = true
            val counts = writer.written
            android.util.Log.i(
                TAG,
                "single-pass export: ${counts[MuxTrack.VIDEO] ?: 0L} video and " +
                    "${counts[MuxTrack.AUDIO] ?: 0L} audio samples muxed",
            )
            return SinglePassOutcome.Done(
                if (audioProblem == null) ExportOutcome.Success(output)
                else ExportOutcome.SuccessWithAudioWarning(output, audioProblem),
            )
        } catch (e: Exception) {
            return SinglePassOutcome.Failed(encodeFailure(e, settings.codec.mimeType, width, height), e)
        } finally {
            if (!committed) session.abandon()
        }
    }

    /** The frame-accurate composite encode; a completed encode whose muxer could not finalize is a failure. */
    private fun encodeVideo(
        project: EditorProject,
        plan: TimelineRenderPlan,
        settings: ExportSettings,
        width: Int,
        height: Int,
        durationUs: Long,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        sink: VideoSink,
    ): EncodeOutcome {
        val outcome = encodeVideoLoop(project, plan, settings, width, height, durationUs, onProgress, isCancelled, sink)
        val finalizeProblem = sink.finalizeProblem
        if (outcome is EncodeOutcome.Done && finalizeProblem != null) {
            return EncodeOutcome.Failed(finalizeProblem, null)
        }
        return outcome
    }

    private fun encodeVideoLoop(
        project: EditorProject,
        plan: TimelineRenderPlan,
        settings: ExportSettings,
        width: Int,
        height: Int,
        durationUs: Long,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        sink: VideoSink,
    ): EncodeOutcome {
        // Codec alignment (item 4): hardware encoders reject dimensions that violate THEIR
        // width/height alignment (MediaCodecInfo.VideoCapabilities, typically 2 or 4 on modern
        // ARM64 codecs — NOT 16). The GL canvas renders at the SAME aligned size, so no
        // letterbox is introduced. The aligned size can EXCEED what pre-flight validated (a
        // 1080-capped encoder whose 16-alignment bumps 1080 to 1088): the SAME size gate runs
        // here again, so a direct caller fails loudly instead of crashing the codec mid-encode.
        val (alignedWidth, alignedHeight, sizeProblem) = alignedSizeOrProblem(settings, width, height, codecCapabilities)
        sizeProblem?.let { return EncodeOutcome.Failed(it, null) }
        val videoMime = settings.codec.mimeType
        val session =
            try {
                openEncodeSession(plan, settings, alignedWidth, alignedHeight, durationUs, isCancelled)
            } catch (e: Exception) {
                // The sink owns the output file: an encode that never started abandons it.
                runCatching { sink.close() }
                return EncodeOutcome.Failed(encodeFailure(e, videoMime, alignedWidth, alignedHeight), e)
            }
        try {
            return encodeFrames(session, project, plan, durationUs, onProgress, isCancelled, sink)
        } catch (e: Exception) {
            return EncodeOutcome.Failed(encodeFailure(e, videoMime, alignedWidth, alignedHeight), e)
        } finally {
            session.close(sink)
        }
    }

    /**
     * Everything one encode owns, in the order it was created: the offscreen EGL context, the
     * orchestrator and its decoders, the encoder with its input surface, and the window surface
     * on that input. [close] releases it in the reverse-safe order on every path.
     */
    private class EncodeSession(
        val grid: ExportGrid,
        val telemetry: ExportTelemetry,
        private val gl: GlEncodeResources,
        val encoder: MediaCodec,
        val frameRenderer: FrameRenderer,
    ) {
        val windowCtx: GlRenderContext get() = gl.windowCtx
        /**
         * Teardown on EVERY path — success, failure and cancellation. Order matters: the
         * MediaCodec DECODERS release FIRST, while their output SurfaceTextures and the offscreen
         * EGL context still exist; the encoder's input surface is a WINDOW surface bound to the
         * encoder, not to the decoders.
         */
        fun close(sink: VideoSink?) {
            runCatching { gl.decoders.releaseAll() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { sink?.close() }
            gl.release()
        }
    }

    /** The frame grid of one encode: the exact fps, the frame count and the timeline duration. */
    private class ExportGrid(val fps: Fps, val totalFrames: Int, val durationUs: Long)

    /** The EGL contexts, the orchestrator and the decoders one encode owns. */
    private class GlEncodeResources(
        val offCtx: GlRenderContext,
        val orch: CompositionOrchestrator,
        val decoders: ActiveDecoderPool,
        val encoderInputSurface: android.view.Surface,
        val windowCtx: GlRenderContext,
    ) {
        /** Releases in the order that keeps live codecs alive until their surfaces are gone. */
        fun release() {
            runCatching { decoders.releaseAll() }
            runCatching { windowCtx.release() }
            runCatching { encoderInputSurface.release() }
            runCatching { offCtx.makeCurrent() }
            runCatching { orch.releaseGl() }
            runCatching { offCtx.release() }
        }
    }

    /** Brings up the whole encode; a failure releases what was created and names the failing step. */
    private fun openEncodeSession(
        plan: TimelineRenderPlan,
        settings: ExportSettings,
        alignedWidth: Int,
        alignedHeight: Int,
        durationUs: Long,
        isCancelled: () -> Boolean,
    ): EncodeSession {
        val fps = settings.effectiveFps
        // MASTER GRID (deterministic CFR): the frame grid comes from the ONE testable
        // ExportFrameGrid — exact RATIONAL stepping round(n·1e6·den/num) via FrameTimeMath, total
        // frames cover [0, duration) exactly (gaps included), PTS strictly monotonic.
        val totalFrames = ExportFrameGrid.totalFrames(durationUs, fps).toInt()
        val telemetry = ExportTelemetry(settings.effectiveNominalFps, durationUs, totalFrames.toLong())
        // The orchestrator renders at the ALIGNED dimensions (parity between the GL canvas and
        // the encoder input surface).
        val orch = CompositionOrchestrator(context, alignedWidth, alignedHeight, cutoutBlocking = true)
        var offCtx: GlRenderContext? = null
        var decoders: ActiveDecoderPool? = null
        var encoder: MediaCodec? = null
        var inputSurface: android.view.Surface? = null
        var windowCtx: GlRenderContext? = null
        try {
            // ONE offscreen context, CURRENT before ANY GL object creation (orchestrator
            // textures + OES sources), kept for the whole encode.
            val off = GlRenderContext.createOffscreen() ?: setupProblem("Could not create the offscreen EGL context for export.")
            offCtx = off
            if (!off.makeCurrent()) setupProblem("Could not make the offscreen EGL context current.")
            val pool =
                ActiveDecoderPool(
                    context, plan,
                    { clipId -> orch.attachVideoSource(clipId) },
                ) { clipId ->
                    // Free the clip's OES source when its decoder goes away — bounded SurfaceTexture/HandlerThread
                    // usage on long timelines (decoders were bounded; the textures were not).
                    orch.releaseVideoSource(clipId)
                }
            decoders = pool
            // (Decoder creation is LAZY per active clip — a source that cannot be opened fails the export
            // by NAME inside the frame loop, never by silently dropping its layer.)

            // MediaCodec surface-input lifecycle (strict):
            //   configure(COLOR_FormatSurface) → createInputSurface() → start()
            // Calling createInputSurface after start() throws:
            // IllegalStateException: ... valid only at Configured state; currently at Running state
            val codec = createAndConfigureEncoder(settings, alignedWidth, alignedHeight)
            encoder = codec
            val surface = try {
                codec.createInputSurface()
            } catch (e: Exception) {
                runCatching { codec.release() }
                encoder = null
                throw e
            }
            inputSurface = surface
            try {
                startConfiguredEncoder(codec)
            } catch (e: Exception) {
                // surface + codec cleaned by outer releaseEncodeResources via encoder/inputSurface locals
                throw e
            }
            // The encoder's input surface gets an EGL WINDOW surface on the
            // SAME display+context — drawing into it stays in the same GL context (no texture
            // invalidation).
            val window =
                GlRenderContext.createWindowOn(surface, off)
                    ?: setupProblem("Could not bind the encoder input surface to EGL.")
            windowCtx = window
            val failureOf = { pool.failures.firstOrNull() }
            val frameRenderer = FrameRenderer(orch, pool, window, telemetry, isCancelled, failureOf)
            val gl = GlEncodeResources(off, orch, pool, surface, window)
            val grid = ExportGrid(fps, totalFrames, durationUs)
            return EncodeSession(grid, telemetry, gl, codec, frameRenderer)
        } catch (e: Exception) {
            releaseEncodeResources(decoders, encoder, windowCtx, inputSurface, orch, offCtx)
            throw e
        }
    }

    private fun setupProblem(message: String): Nothing = throw EncodeSetupException(message)

    /** The encoder format and the encoder itself; a codec failure names the step that failed. */
    /**
     * Creates and configures the video encoder for surface input.
     * Does NOT start the codec — [MediaCodec.createInputSurface] must be called
     * while the codec is still in the Configured state (after configure, before start).
     * Starting too early produces:
     * IllegalStateException: setInputSurface() / createInputSurface() is valid only at Configured state;
     * currently at Running state.
     */
    private fun createAndConfigureEncoder(settings: ExportSettings, alignedWidth: Int, alignedHeight: Int): MediaCodec {
        val videoMime = settings.codec.mimeType
        val nominalFps = settings.effectiveNominalFps
        val format = MediaFormat.createVideoFormat(videoMime, alignedWidth, alignedHeight).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            // Bitrate floor 400 kbps (item 4): LOW presets on small frames
            // compute ~300 kbps which hardware encoders clamp or reject.
            setInteger(
                MediaFormat.KEY_BIT_RATE,
                EncoderConfigPolicy.safeBitrate(settings.quality.bitsPerPixel, alignedWidth, alignedHeight, nominalFps),
            )
            // KEY_FRAME_RATE is an Int rate-control HINT: the fractional part of an NTSC rate cannot be
            // expressed, so the nominal integer (29.97 → 30) goes in — the REAL cadence is delivered per
            // frame by eglPresentationTimeANDROID from the exact rational grid, so muxer timestamps stay
            // exact regardless of this hint.
            setInteger(MediaFormat.KEY_FRAME_RATE, nominalFps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // PROFILE/LEVEL: request the encoder's BEST advertised profile
            // (AVC High > Main > Baseline; HEVC Main) and the SMALLEST advertised level that fits
            // the output size × fps — set only when the chosen component advertises them, so the
            // encoder default applies untouched on devices with no matching entries. High profile
            // (CABAC + 8x8 transform) encodes visibly better than Baseline at the same bitrate.
            codecCapabilities.applyEncoderProfile(this, videoMime, alignedWidth, alignedHeight, nominalFps)
        }
        val encoder =
            try {
                MediaCodec.createEncoderByType(videoMime)
            } catch (e: Exception) {
                encoderFailure("created", e)
            }
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            runCatching { encoder.release() }
            encoderFailure("configured", e)
        }
        return encoder
    }

    private fun startConfiguredEncoder(encoder: MediaCodec) {
        try {
            encoder.start()
        } catch (e: Exception) {
            runCatching { encoder.release() }
            encoderFailure("started", e)
        }
    }

    private fun encoderFailure(stage: String, e: Exception): Nothing = throw EncoderSetupException(stage, e)

    /** The frame loop, the end-of-stream signal and the final drain. */
    private fun encodeFrames(
        session: EncodeSession,
        project: EditorProject,
        plan: TimelineRenderPlan,
        durationUs: Long,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
        sink: VideoSink,
    ): EncodeOutcome {
        // FIXED TIME-STEP LOOP (CFR enforcement): t advances by frameDurationUs from 0 to durationUs.
        // A clip boundary or transition can NEVER reset PTS.
        var frame = 0
        while (frame < session.grid.totalFrames) {
            if (isCancelled()) return EncodeOutcome.Cancelled
            val t = ExportFrameGrid.frameTimeUs(frame.toLong(), session.grid.fps, durationUs)
            session.frameRenderer.renderFrame(project, plan, t, frame)?.let { return it }
            // MONOTONIC PTS (item 2): the frame is timestamped from the MASTER-CLOCK grid — n *
            // frameDurationUs, in NANOSECONDS for the EGL extension (µs × 1000).
            presentFrame(session, frame)?.let { return EncodeOutcome.Failed(it, null) }
            session.telemetry.onFrameRendered(ExportFrameGrid.videoPtsUs(frame.toLong(), session.grid.fps))
            onProgress(frame.toFloat() / session.grid.totalFrames)

            // Drain encoder output into the muxer (non-blocking poll). The boundary
            // reports the PTS of the frame JUST rendered — computed BEFORE frame++
            // (the old order stepped the counter first and passed the NEXT frame's pts).
            val justRenderedPtsUs = ExportFrameGrid.videoPtsUs(frame.toLong(), session.grid.fps)
            frame++
            val drain = drainEncoder(session.encoder, sink, false)
            if (drain is EncodeOutcome.Failed) return drain
            sink.onFrameBoundary(justRenderedPtsUs)
        }
        // EOS GATE (item 2): the end-of-stream signal is sent ONLY after the time-step loop completed
        // (t reached durationUs) — and the final drain below must see the codec's EOS flag before the
        // muxer stops (encoderDrained=true is implied by a Done drain).
        check(ExportFrameGrid.maySignalEos(durationUs, durationUs, encoderDrained = true)) {
            "EOS signalled before the master clock reached the timeline end."
        }
        session.encoder.signalEndOfInputStream()
        sink.onVideoEnded()
        val drainResult = drainEncoder(session.encoder, sink, true)
        if (drainResult is EncodeOutcome.Failed) return drainResult
        android.util.Log.i(
            "ClipForgeExport",
            "video encode done: ${sink.samples} samples muxed of ${session.grid.totalFrames} frames @ ${session.grid.fps.display}fps",
        )
        // M15: the old 50% threshold silently accepted nearly half the frames dropped. Allow
        // a small tail loss (last partial GOP) only: below 90% is a failed encode.
        if (sink.samples < session.grid.totalFrames * 9L / 10L) {
            return EncodeOutcome.Failed("Encoder produced only ${sink.samples} of ${session.grid.totalFrames} frames.", null)
        }
        // Per-track telemetry (item 5): logged on EVERY export, success or failure — the report
        // carries rendered/expected frames and the per-track durations for the field.
        android.util.Log.i("ClipForgeExport", session.telemetry.report())
        session.telemetry.earlyTerminatedTrack()?.let { early ->
            android.util.Log.e("ClipForgeExport", "video encode $early")
        }
        return EncodeOutcome.Done
    }

    /**
     * Hands frame [frame] to the encoder with its grid timestamp. Returns the reason the export
     * must stop, or null: the swap's RETURN is checked because a failed swap silently dropped
     * frames from the encoder input (truncated output with no error anywhere).
     */
    private fun presentFrame(session: EncodeSession, frame: Int): String? {
        val ptsUs = ExportFrameGrid.videoPtsUs(frame.toLong(), session.grid.fps)
        val ptsNs = ptsUs * 1000L
        if (!EGLExt.eglPresentationTimeANDROID(session.windowCtx.display, session.windowCtx.eglSurface, ptsNs)) {
            return "eglPresentationTimeANDROID failed for frame $frame — the encoder would receive wall-clock timestamps."
        }
        return if (session.windowCtx.swap()) null else "eglSwapBuffers failed on the encoder input surface at frame $frame."
    }

    /** Releases whatever of an encode exists when its setup fails midway. */
    private fun releaseEncodeResources(
        decoders: ActiveDecoderPool?,
        encoder: MediaCodec?,
        windowCtx: GlRenderContext?,
        inputSurface: android.view.Surface?,
        orch: CompositionOrchestrator,
        offCtx: GlRenderContext?,
    ) {
        runCatching { decoders?.releaseAll() }
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        runCatching { windowCtx?.release() }
        runCatching { inputSurface?.release() }
        runCatching { offCtx?.makeCurrent() }
        runCatching { orch.releaseGl() }
        runCatching { offCtx?.release() }
    }

    /** The GL-side collaborators of one encode; every call runs on the encode's render thread. */
    private class FrameRenderer(
        private val orch: CompositionOrchestrator,
        private val decoderPool: ActiveDecoderPool?,
        private val windowCtx: GlRenderContext,
        private val telemetry: ExportTelemetry,
        private val isCancelled: () -> Boolean,
        private val decoderFailure: () -> String?,
    ) {
        /**
         * Advances the active clips' decoders to timeline time [t] and renders the composite
         * for frame [frame]. Returns the outcome the export must end with, or null to go on.
         */
        fun renderFrame(project: EditorProject, plan: TimelineRenderPlan, t: Long, frame: Int): EncodeOutcome? {
            if (!windowCtx.makeCurrent()) {
                return EncodeOutcome.Failed("Export GL context was lost mid-encode.", null)
            }
            // Advance the active clips' decoders to t (timeline → source time), then WAIT for + latch
            // their newest frames into the OES textures (review A4: renderFrameAt queues the decode;
            // delivery to the texture is asynchronous, so the wait is what makes the composite sample the
            // frame AT t).
            for (seg in plan.candidatesAt(t)) {
                val d = decoderPool?.decoderFor(seg) ?: continue
                // The SHARED timeline→source mapping (identical to the preview engine — Segment.sourceUsAt).
                val sourceUs = seg.sourceUsAt(t)
                // Snapshot the arrival counter BEFORE releasing the decoder buffer: the frame-available
                // callback can fire during renderFrameAt, and awaitNewFrame()'s own snapshot would then
                // already include the new frame — the wait would stall a full timeout for a second frame that
                // never comes and return false (stale frame).
                val seenBefore = orch.videoSource(seg.clipId)?.arrivals() ?: -1L
                // Wait for arrival ONLY when a new frame was actually sent; a repeated source frame (slow
                // motion, 24->30 fps) has nothing coming and would stall for the whole timeout.
                if (d.renderFrameAt(sourceUs, isCancelled)) {
                    orch.updateVideoFrame(seg.clipId, waitForArrival = true, seenBefore = seenBefore)
                } else if (sourceUs > 0) {
                    telemetry.onSourceFrameDuplicated()
                }
            }
            // A decoder that could not be created/opened for an ACTIVE clip FAILS the export by name —
            // never a silently missing layer (decoderFor records the failure).
            decoderFailure()?.let { failure -> return EncodeOutcome.Failed(failure, null) }
            orch.renderFrame(project, plan, t, targetFbo = 0)
            // A background-removal inference that produced no matte for THIS frame FAILS the
            // export by name — never an exported frame with its full background (or, with the
            // invert option, a blank one) reported as a successful cutout.
            if (orch.cutoutInferenceFailed) {
                return EncodeOutcome.Failed(
                    "Background removal could not analyse frame $frame " +
                        "(the segmentation model is unavailable or failed). " +
                        "Check Google Play services and your connection, then export again.",
                    null,
                )
            }
            // An image layer that failed to decode FAILS the export by name — never a silently black
            // exported frame.
            orch.failedImageSourceIds.firstOrNull()?.let { failedId ->
                val name = project.mediaSources.images.firstOrNull { it.id == failedId }?.displayName ?: failedId
                return EncodeOutcome.Failed(
                    "Image '$name' could not be loaded (unsupported or corrupt). " +
                        "Remove or re-link it before exporting.",
                    null,
                )
            }
            // Release decoders whose clips ended (t is monotonic in
            // export — bounded codec usage on long timelines).
            decoderPool?.releaseEnded(t, graceUs = 0L)
            return null
        }
    }

    /**
     * Standard encoder-drain loop (MediaCodec wiki pattern). hardening: the EOS drain is BOUNDED —
     * an encoder that never emits its EOS flag (codec error) terminates after EOS_DRAIN_LIMIT
     * empty dequeues with a Failure instead of spinning forever.
     */
    private fun drainEncoder(
        encoder: MediaCodec,
        sink: VideoSink,
        endOfStream: Boolean,
    ): EncodeOutcome {
        val bufferInfo = MediaCodec.BufferInfo()
        val timeoutUs = if (endOfStream) 10_000L else 0L
        var emptySpins = 0
        while (true) {
            val out = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                out == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return EncodeOutcome.Done   // got what we need for now
                    emptySpins++
                    if (emptySpins >= EOS_DRAIN_LIMIT) {
                        return EncodeOutcome.Failed(
                            "Encoder did not signal end-of-stream after " +
                                "${EOS_DRAIN_LIMIT} drains; the codec may be in an error state.",
                            null,
                        )
                    }
                }
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    // The encoder's ACTUAL output format (csd/esds included).
                    sink.onFormat(encoder.outputFormat)
                    emptySpins = 0
                }
                out >= 0 -> {
                    emptySpins = 0
                    val buf = encoder.getOutputBuffer(out)
                    val isConfig = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && bufferInfo.size > 0 && buf != null) {
                        if (!sink.ready) {
                            // Some encoders emit data before FORMAT_CHANGED: never drop it
                            // silently — fail by name instead of producing a short file.
                            encoder.releaseOutputBuffer(out, false)
                            return EncodeOutcome.Failed(
                                "Encoder produced data before announcing its output format.", null,
                            )
                        }
                        buf.position(bufferInfo.offset)
                        buf.limit(bufferInfo.offset + bufferInfo.size)
                        sink.onSample(buf, bufferInfo)
                    }
                    encoder.releaseOutputBuffer(out, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        return EncodeOutcome.Done
                    }
                }
                else -> return EncodeOutcome.Done
            }
        }
    }

    /** Re-muxes video + the mixdown WAV into the final MP4 (audio track). */
    /**
     * Queries the device's encoder list for [videoMime] components and stamps the CHOSEN
     * Profile/level onto [format]: AVC High > Main > Baseline (or HEVC Main), with the
     * smallest advertised level that fits [width]x[height]@[fps]. When nothing matches — or the
     * codec list is unavailable — the format stays untouched and the encoder's own defaults apply
     * (the same behavior as before this change, on exactly the devices where guessing would be
     * harmful).
     */
    /**
     * The codec-aligned output size for [videoMime] — the exact alignment [encodeVideo]
     * applies (see [encoderConstraintsFor]). Public for the preview-parity instrumented
     * test: the reference composite must render at the SAME size the export encodes at.
     */
    fun alignedOutputSize(videoMime: String, width: Int, height: Int): Pair<Int, Int> {
        val constraints = codecCapabilities.encoderConstraintsFor(videoMime)
        return EncoderConfigPolicy.alignToCodec(
            width, height, constraints.widthAlignment, constraints.heightAlignment,
        )
    }

    private companion object {
        /**
         * Bounded EOS drain — after this many consecutive empty 10ms dequeues the encoder is declared
         * stalled (~5s) and the export fails with a named reason instead of hanging forever.
         */
        const val EOS_DRAIN_LIMIT = 500
    }
}